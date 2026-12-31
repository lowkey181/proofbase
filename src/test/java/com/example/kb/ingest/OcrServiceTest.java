package com.example.kb.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

/** D-06 / D-16：OCR 混淆率为 1 - correct/expected，可以从各分量重新计算。 */
class OcrServiceTest {

    @Test
    void confusionRateIsRecomputableFromComponents() {
        double rate = OcrService.confusionRate("abcdefghij", "abcdefghij");
        assertThat(rate).isCloseTo(0.0, within(1e-9));

        // 10 个真值字符里 LCS 还原出 8 个 -> 0.2
        double partial = OcrService.confusionRate("abcdefghXX", "abcdefghij");
        assertThat(partial).isCloseTo(0.2, within(1e-9));
        assertThat(1.0 - 8.0 / 10.0).isCloseTo(partial, within(1e-9));
    }

    @Test
    void whitespaceIsIgnoredAndBoundsAreClamped() {
        assertThat(OcrService.confusionRate("员 工 手 册", "员工手册")).isCloseTo(0.0, within(1e-9));
        assertThat(OcrService.confusionRate("", "员工手册")).isCloseTo(1.0, within(1e-9));
        assertThat(OcrService.confusionRate("x", "")).isCloseTo(0.0, within(1e-9));
    }

    @Test
    void groundTruthFixtureMatchesScanSample() throws Exception {
        String groundTruth = java.nio.file.Files.readString(java.nio.file.Path.of("samples", "seed", "scan_lowres.gt.txt"));
        assertThat(groundTruth).isNotBlank();
        // 文本一致 -> 满分；少一个字符 -> 扣 1/len
        assertThat(OcrService.confusionRate(groundTruth, groundTruth)).isCloseTo(0.0, within(1e-9));
        String stripped = groundTruth.replaceAll("\\s+", "");
        String dropped = stripped.substring(0, stripped.length() - 1);
        assertThat(OcrService.confusionRate(dropped, groundTruth)).isCloseTo(1.0 / stripped.length(), within(1e-9));
    }

    @Test
    void projectionVarianceRespondsToSkewAngle() {
        OcrService service = new OcrService(new com.example.kb.config.KbProperties());
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(240, 120, java.awt.image.BufferedImage.TYPE_BYTE_GRAY);
        java.awt.Graphics2D g = image.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, 240, 120);
        g.setColor(java.awt.Color.BLACK);
        for (int line = 0; line < 6; line++) {
            int y = 15 + line * 18;
            g.fillRect(10, y, 220, 4);
        }
        g.dispose();
        double horizontal = service.projectionVariance(image, 0);
        double skewed = service.projectionVariance(image, 4);
        assertThat(horizontal).isGreaterThan(skewed);
    }
}
