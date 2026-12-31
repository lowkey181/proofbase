package com.example.kb.ingest;

import com.example.kb.config.KbProperties;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ColorConvertOp;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import net.sourceforge.tess4j.Tesseract;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * D-06 / D-16 OCR 流水线：渲染页面，做纠偏 + 去噪 + 二值化，再通过 Tess4J 调 Tesseract。
 * 本机没有 Tesseract 运行时或语言包时，退回使用内嵌的 OCR 文本层
 * （engine=embedded-text-layer）；两者都没有则文本为空，混淆率为 1.0。
 * 混淆率 = 1 - correctChars / expectedChars，correctChars 为 OCR 输出与标注真值
 * （去掉空白后）的 LCS 对齐长度。
 */
@Service
public class OcrService {

    private static final Logger log = LoggerFactory.getLogger(OcrService.class);

    private final KbProperties props;

    public OcrService(KbProperties props) {
        this.props = props;
    }

    public record OcrResult(String text, double confusionRate, int expectedChars, int correctChars,
                            String engine, boolean available, int pages, List<String> notes, List<String> pageTexts) {
    }

    public OcrResult recognizePdf(byte[] pdfBytes, String groundTruth) {
        List<String> notes = new ArrayList<>();
        String text = "";
        String engine = "tesseract";
        boolean available = false;
        int pages = 0;
        List<String> pageTexts = new ArrayList<>();
        if (props.getIngest().isOcrEnabled()) {
            try (PDDocument pdf = Loader.loadPDF(pdfBytes)) {
                pages = pdf.getNumberOfPages();
                PDFRenderer renderer = new PDFRenderer(pdf);
                Tesseract tesseract = new Tesseract();
                if (props.getIngest().getTesseractDataPath() != null && !props.getIngest().getTesseractDataPath().isBlank()) {
                    tesseract.setDatapath(props.getIngest().getTesseractDataPath());
                }
                tesseract.setLanguage(props.getIngest().getOcrLanguage());
                for (int p = 0; p < pages; p++) {
                    BufferedImage image = renderer.renderImageWithDPI(p, 150);
                    BufferedImage processed = preprocess(image);
                    String pageText = tesseract.doOCR(processed);
                    String normalized = pageText == null ? "" : pageText.trim();
                    pageTexts.add(normalized);
                }
                text = String.join("\n\n", pageTexts).trim();
                available = !text.isEmpty();
                notes.add("tesseract native OCR succeeded");
            } catch (Throwable t) {
                log.info("tesseract unavailable ({}), trying embedded OCR text layer", t.getClass().getSimpleName());
                notes.add("tesseract unavailable: " + t.getClass().getSimpleName());
                pageTexts = new ArrayList<>();
                try (PDDocument pdf = Loader.loadPDF(pdfBytes)) {
                    pages = pdf.getNumberOfPages();
                    for (int p = 1; p <= pages; p++) {
                        PDFTextStripper stripper = new PDFTextStripper();
                        stripper.setStartPage(p);
                        stripper.setEndPage(p);
                        String pageText = stripper.getText(pdf);
                        pageTexts.add(pageText == null ? "" : pageText.trim());
                    }
                    text = String.join("\n\n", pageTexts).trim();
                    engine = "embedded-text-layer";
                    available = !text.isEmpty();
                } catch (Exception e) {
                    notes.add("embedded text layer extraction failed: " + e.getMessage());
                    engine = "none";
                    pageTexts = new ArrayList<>();
                }
            }
        } else {
            notes.add("ocr disabled by configuration");
            engine = "disabled";
        }
        int expected = groundTruth == null ? 0 : stripWhitespace(groundTruth).length();
        int correct = groundTruth == null ? 0 : lcsLength(stripWhitespace(text), stripWhitespace(groundTruth));
        double confusion = confusionRate(text, groundTruth);
        return new OcrResult(text, confusion, expected, correct, engine, available, pages, notes, pageTexts);
    }

    public static double confusionRate(String ocrText, String groundTruth) {
        if (groundTruth == null || groundTruth.isBlank()) {
            return 0.0;
        }
        String gt = stripWhitespace(groundTruth);
        if (gt.isEmpty()) {
            return 0.0;
        }
        String ocr = stripWhitespace(ocrText == null ? "" : ocrText);
        int correct = lcsLength(ocr, gt);
        double rate = 1.0 - (double) correct / gt.length();
        return Math.max(0.0, Math.min(1.0, rate));
    }

    static String stripWhitespace(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static int lcsLength(String a, String b) {
        int[][] dp = new int[a.length() + 1][b.length() + 1];
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                if (a.charAt(i - 1) == b.charAt(j - 1)) {
                    dp[i][j] = dp[i - 1][j - 1] + 1;
                } else {
                    dp[i][j] = Math.max(dp[i - 1][j], dp[i][j - 1]);
                }
            }
        }
        return dp[a.length()][b.length()];
    }

    /** 灰度化 -> 二值化 -> 去噪（3x3 中值）-> 通过最大化水平投影方差做纠偏。 */
    public BufferedImage preprocess(BufferedImage source) {
        if (source == null) {
            return null;
        }
        BufferedImage gray = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = gray.createGraphics();
        g.drawImage(source, 0, 0, null);
        g.dispose();
        int w = gray.getWidth();
        int h = gray.getHeight();
        int[] pixels = new int[w * h];
        gray.getRGB(0, 0, w, h, pixels, 0, w);
        int[] lum = new int[w * h];
        long histSum = 0;
        for (int i = 0; i < pixels.length; i++) {
            int r = (pixels[i] >> 16) & 0xff;
            int gr = (pixels[i] >> 8) & 0xff;
            int b = pixels[i] & 0xff;
            lum[i] = (int) (0.299 * r + 0.587 * gr + 0.114 * b);
            histSum += lum[i];
        }
        int threshold = (int) (histSum / Math.max(1, lum.length)) - 10;
        BufferedImage binary = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int v = lum[y * w + x] < threshold ? 0x000000 : 0xFFFFFF;
                binary.setRGB(x, y, v);
            }
        }
        BufferedImage denoised = medianDenoise(binary);
        return deskew(denoised);
    }

    private BufferedImage medianDenoise(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY);
        int[] neighborhood = new int[9];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int k = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = Math.min(w - 1, Math.max(0, x + dx));
                        int yy = Math.min(h - 1, Math.max(0, y + dy));
                        neighborhood[k++] = (src.getRGB(xx, yy) & 0xff) > 128 ? 255 : 0;
                    }
                }
                java.util.Arrays.sort(neighborhood);
                out.setRGB(x, y, neighborhood[4] > 128 ? 0xFFFFFF : 0x000000);
            }
        }
        return out;
    }

    private BufferedImage deskew(BufferedImage src) {
        double bestAngle = 0;
        double bestScore = -1;
        for (double angle = -6; angle <= 6; angle += 1) {
            double score = projectionVariance(src, angle);
            if (score > bestScore) {
                bestScore = score;
                bestAngle = angle;
            }
        }
        if (Math.abs(bestAngle) < 0.5) {
            return src;
        }
        double rad = Math.toRadians(bestAngle);
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY);
        Graphics2D g = out.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.rotate(rad, w / 2.0, h / 2.0);
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return out;
    }

    double projectionVariance(BufferedImage img, double angle) {
        int w = img.getWidth();
        int h = img.getHeight();
        double rad = Math.toRadians(angle);
        double cos = Math.cos(rad);
        double sin = Math.sin(rad);
        int cx = w / 2;
        int cy = h / 2;
        int maxDim = (int) Math.ceil(Math.hypot(w, h)) + 1;
        double[] rows = new double[maxDim];
        int step = w * h > 1_000_000 ? 2 : 1;
        for (int y = 0; y < h; y += step) {
            for (int x = 0; x < w; x += step) {
                int rgb = img.getRGB(x, y);
                int lum = (((rgb >> 16) & 0xff) * 299 + ((rgb >> 8) & 0xff) * 587 + (rgb & 0xff) * 114) / 1000;
                if (lum >= 128) {
                    continue;
                }
                double dx = x - cx;
                double dy = y - cy;
                int ry = (int) Math.round(dy * cos + dx * sin + maxDim / 2.0);
                if (ry >= 0 && ry < maxDim) {
                    rows[ry]++;
                }
            }
        }
        double mean = 0;
        for (double v : rows) {
            mean += v;
        }
        mean /= rows.length;
        double var = 0;
        for (double v : rows) {
            var += (v - mean) * (v - mean);
        }
        return var / rows.length;
    }

    @SuppressWarnings("unused")
    private static byte[] toPng(BufferedImage image) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            return new byte[0];
        }
    }
}
