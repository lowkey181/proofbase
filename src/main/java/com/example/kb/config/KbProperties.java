package com.example.kb.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * 所有可调参数都在 kb.* 前缀下（规范 11.4），可通过 application.yml 中的环境变量覆盖。
 * 这里的默认值与 application.yml 保持一致；Java 里不写死任何模型或地址相关的配置。
 */
@ConfigurationProperties(prefix = "kb")
public class KbProperties {

    private Store store = new Store();
    private Storage storage = new Storage();
    private Ingest ingest = new Ingest();
    private Chunk chunk = new Chunk();
    private Build build = new Build();
    private Outbox outbox = new Outbox();
    private Retrieval retrieval = new Retrieval();
    private Cache cache = new Cache();
    private Session session = new Session();
    private Graph graph = new Graph();
    private Map<String, ModelProps> model = new LinkedHashMap<>();
    private Eval eval = new Eval();
    private Deploy deploy = new Deploy();
    private Reconcile reconcile = new Reconcile();
    private Observability observability = new Observability();
    private Security security = new Security();

    public ModelProps model(String kind) {
        if ("graph".equals(kind)) {
            return graphModel();
        }
        ModelProps p = model.get(kind);
        if (p == null) {
            throw new IllegalStateException("missing model config kb.model." + kind);
        }
        p.setKind(kind);
        return p;
    }

    /**
     * 图谱模型通道使用的独立生成模型。kb.graph.model 未配置 provider 时回退到 kb.model.generation，
     * 这样图谱抽取与问答可以分别使用不同模型（例如图谱用轻量模型、问答用高质量模型）。
     */
    public ModelProps graphModel() {
        ModelProps g = graph.getModel();
        if (g == null || g.getProvider() == null || g.getProvider().isBlank()) {
            return model("generation");
        }
        g.setKind("graph");
        return g;
    }

    public Store getStore() { return store; }
    public void setStore(Store store) { this.store = store; }
    public Storage getStorage() { return storage; }
    public void setStorage(Storage storage) { this.storage = storage; }
    public Ingest getIngest() { return ingest; }
    public void setIngest(Ingest ingest) { this.ingest = ingest; }
    public Chunk getChunk() { return chunk; }
    public void setChunk(Chunk chunk) { this.chunk = chunk; }
    public Build getBuild() { return build; }
    public void setBuild(Build build) { this.build = build; }
    public Outbox getOutbox() { return outbox; }
    public void setOutbox(Outbox outbox) { this.outbox = outbox; }
    public Retrieval getRetrieval() { return retrieval; }
    public void setRetrieval(Retrieval retrieval) { this.retrieval = retrieval; }
    public Cache getCache() { return cache; }
    public void setCache(Cache cache) { this.cache = cache; }
    public Session getSession() { return session; }
    public void setSession(Session session) { this.session = session; }
    public Graph getGraph() { return graph; }
    public void setGraph(Graph graph) { this.graph = graph; }
    public Map<String, ModelProps> getModel() { return model; }
    public void setModel(Map<String, ModelProps> model) { this.model = model; }
    public Eval getEval() { return eval; }
    public void setEval(Eval eval) { this.eval = eval; }
    public Deploy getDeploy() { return deploy; }
    public void setDeploy(Deploy deploy) { this.deploy = deploy; }
    public Reconcile getReconcile() { return reconcile; }
    public void setReconcile(Reconcile reconcile) { this.reconcile = reconcile; }
    public Observability getObservability() { return observability; }
    public void setObservability(Observability observability) { this.observability = observability; }
    public Security getSecurity() { return security; }
    public void setSecurity(Security security) { this.security = security; }

    public static class Store {
        private String pgUrl;
        private String pgUsername;
        private String pgPassword;
        private String esUrl;
        private String esUsername;
        private String esPassword;
        private String neo4jUri;
        private String neo4jUsername;
        private String neo4jPassword;
        private String redisHost;
        private int redisPort = 6379;
        private String redisPassword;
        private Duration connectTimeout = Duration.ofSeconds(2);
        private Duration requestTimeout = Duration.ofSeconds(5);

        public String getPgUrl() { return pgUrl; }
        public void setPgUrl(String pgUrl) { this.pgUrl = pgUrl; }
        public String getPgUsername() { return pgUsername; }
        public void setPgUsername(String pgUsername) { this.pgUsername = pgUsername; }
        public String getPgPassword() { return pgPassword; }
        public void setPgPassword(String pgPassword) { this.pgPassword = pgPassword; }
        public String getEsUrl() { return esUrl; }
        public void setEsUrl(String esUrl) { this.esUrl = esUrl; }
        public String getEsUsername() { return esUsername; }
        public void setEsUsername(String esUsername) { this.esUsername = esUsername; }
        public String getEsPassword() { return esPassword; }
        public void setEsPassword(String esPassword) { this.esPassword = esPassword; }
        public String getNeo4jUri() { return neo4jUri; }
        public void setNeo4jUri(String neo4jUri) { this.neo4jUri = neo4jUri; }
        public String getNeo4jUsername() { return neo4jUsername; }
        public void setNeo4jUsername(String neo4jUsername) { this.neo4jUsername = neo4jUsername; }
        public String getNeo4jPassword() { return neo4jPassword; }
        public void setNeo4jPassword(String neo4jPassword) { this.neo4jPassword = neo4jPassword; }
        public String getRedisHost() { return redisHost; }
        public void setRedisHost(String redisHost) { this.redisHost = redisHost; }
        public int getRedisPort() { return redisPort; }
        public void setRedisPort(int redisPort) { this.redisPort = redisPort; }
        public String getRedisPassword() { return redisPassword; }
        public void setRedisPassword(String redisPassword) { this.redisPassword = redisPassword; }
        public Duration getConnectTimeout() { return connectTimeout; }
        public void setConnectTimeout(Duration connectTimeout) { this.connectTimeout = connectTimeout; }
        public Duration getRequestTimeout() { return requestTimeout; }
        public void setRequestTimeout(Duration requestTimeout) { this.requestTimeout = requestTimeout; }
    }

    public static class Storage {
        private String root = "./data/storage";

        public String getRoot() { return root; }
        public void setRoot(String root) { this.root = root; }
    }

    public static class Ingest {
        private DataSize maxFileSize = DataSize.ofMegabytes(50);
        private int maxPages = 500;
        private int minCharsPerPage = 20;
        private double maxBlankPageRatio = 0.30;
        private double maxReplacementCharRatio = 0.05;
        private Duration staleThreshold = Duration.ofHours(24);
        private boolean ocrEnabled = true;
        private String ocrLanguage = "chi_sim+eng";
        private String tesseractDataPath = "";
        private String groundTruthDir = "./samples/seed";
        private int maxZipEntries = 2000;
        private boolean sourcePollEnabled = true;
        private Duration sourcePollInterval = Duration.ofMinutes(30);

        public DataSize getMaxFileSize() { return maxFileSize; }
        public void setMaxFileSize(DataSize maxFileSize) { this.maxFileSize = maxFileSize; }
        public int getMaxPages() { return maxPages; }
        public void setMaxPages(int maxPages) { this.maxPages = maxPages; }
        public int getMinCharsPerPage() { return minCharsPerPage; }
        public void setMinCharsPerPage(int minCharsPerPage) { this.minCharsPerPage = minCharsPerPage; }
        public double getMaxBlankPageRatio() { return maxBlankPageRatio; }
        public void setMaxBlankPageRatio(double maxBlankPageRatio) { this.maxBlankPageRatio = maxBlankPageRatio; }
        public double getMaxReplacementCharRatio() { return maxReplacementCharRatio; }
        public void setMaxReplacementCharRatio(double maxReplacementCharRatio) { this.maxReplacementCharRatio = maxReplacementCharRatio; }
        public Duration getStaleThreshold() { return staleThreshold; }
        public void setStaleThreshold(Duration staleThreshold) { this.staleThreshold = staleThreshold; }
        public boolean isOcrEnabled() { return ocrEnabled; }
        public void setOcrEnabled(boolean ocrEnabled) { this.ocrEnabled = ocrEnabled; }
        public String getOcrLanguage() { return ocrLanguage; }
        public void setOcrLanguage(String ocrLanguage) { this.ocrLanguage = ocrLanguage; }
        public String getTesseractDataPath() { return tesseractDataPath; }
        public void setTesseractDataPath(String tesseractDataPath) { this.tesseractDataPath = tesseractDataPath; }
        public String getGroundTruthDir() { return groundTruthDir; }
        public void setGroundTruthDir(String groundTruthDir) { this.groundTruthDir = groundTruthDir; }
        public int getMaxZipEntries() { return maxZipEntries; }
        public void setMaxZipEntries(int maxZipEntries) { this.maxZipEntries = maxZipEntries; }
        public boolean isSourcePollEnabled() { return sourcePollEnabled; }
        public void setSourcePollEnabled(boolean sourcePollEnabled) { this.sourcePollEnabled = sourcePollEnabled; }
        public Duration getSourcePollInterval() { return sourcePollInterval; }
        public void setSourcePollInterval(Duration sourcePollInterval) { this.sourcePollInterval = sourcePollInterval; }
    }

    public static class Chunk {
        private int windowTokens = 400;
        private double overlapRatio = 0.15;
        private int maxTokens = 1024;
        private int adjacentBlocks = 0;
        private double semanticThreshold = 0.72;
        private boolean parentChildEnabled = false;
        private int minChars = 8;

        public int getWindowTokens() { return windowTokens; }
        public void setWindowTokens(int windowTokens) { this.windowTokens = windowTokens; }
        public double getOverlapRatio() { return overlapRatio; }
        public void setOverlapRatio(double overlapRatio) { this.overlapRatio = overlapRatio; }
        public int getMaxTokens() { return maxTokens; }
        public void setMaxTokens(int maxTokens) { this.maxTokens = maxTokens; }
        public int getAdjacentBlocks() { return adjacentBlocks; }
        public void setAdjacentBlocks(int adjacentBlocks) { this.adjacentBlocks = adjacentBlocks; }
        public double getSemanticThreshold() { return semanticThreshold; }
        public void setSemanticThreshold(double semanticThreshold) { this.semanticThreshold = semanticThreshold; }
        public boolean isParentChildEnabled() { return parentChildEnabled; }
        public void setParentChildEnabled(boolean parentChildEnabled) { this.parentChildEnabled = parentChildEnabled; }
        public int getMinChars() { return minChars; }
        public void setMinChars(int minChars) { this.minChars = minChars; }
    }

    public static class Build {
        private String onConcurrency = "reject";
        private int lockWaitSeconds = 30;
        private int maxLockConnections = 4;
        private boolean async = true;
        private boolean snapshotCleanupEnabled = true;
        private Duration snapshotRetention = Duration.ofDays(30);

        public String getOnConcurrency() { return onConcurrency; }
        public void setOnConcurrency(String onConcurrency) { this.onConcurrency = onConcurrency; }
        public int getLockWaitSeconds() { return lockWaitSeconds; }
        public void setLockWaitSeconds(int lockWaitSeconds) { this.lockWaitSeconds = lockWaitSeconds; }
        public int getMaxLockConnections() { return maxLockConnections; }
        public void setMaxLockConnections(int maxLockConnections) { this.maxLockConnections = maxLockConnections; }
        public boolean isAsync() { return async; }
        public void setAsync(boolean async) { this.async = async; }
        public boolean isSnapshotCleanupEnabled() { return snapshotCleanupEnabled; }
        public void setSnapshotCleanupEnabled(boolean snapshotCleanupEnabled) { this.snapshotCleanupEnabled = snapshotCleanupEnabled; }
        public Duration getSnapshotRetention() { return snapshotRetention; }
        public void setSnapshotRetention(Duration snapshotRetention) { this.snapshotRetention = snapshotRetention; }
    }

    public static class Outbox {
        private int maxRetry = 5;
        private Duration baseDelay = Duration.ofSeconds(1);
        private Duration maxDelay = Duration.ofMinutes(5);
        private Duration pollInterval = Duration.ofSeconds(1);
        private int batchSize = 50;
        private int leaseSeconds = 300;
        private boolean enabled = true;
        private boolean patrolAutoRedrive = false;
        private int patrolRedriveLimit = 20;

        public int getMaxRetry() { return maxRetry; }
        public void setMaxRetry(int maxRetry) { this.maxRetry = maxRetry; }
        public Duration getBaseDelay() { return baseDelay; }
        public void setBaseDelay(Duration baseDelay) { this.baseDelay = baseDelay; }
        public Duration getMaxDelay() { return maxDelay; }
        public void setMaxDelay(Duration maxDelay) { this.maxDelay = maxDelay; }
        public Duration getPollInterval() { return pollInterval; }
        public void setPollInterval(Duration pollInterval) { this.pollInterval = pollInterval; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public int getLeaseSeconds() { return leaseSeconds; }
        public void setLeaseSeconds(int leaseSeconds) { this.leaseSeconds = leaseSeconds; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean isPatrolAutoRedrive() { return patrolAutoRedrive; }
        public void setPatrolAutoRedrive(boolean patrolAutoRedrive) { this.patrolAutoRedrive = patrolAutoRedrive; }
        public int getPatrolRedriveLimit() { return patrolRedriveLimit; }
        public void setPatrolRedriveLimit(int patrolRedriveLimit) { this.patrolRedriveLimit = patrolRedriveLimit; }
    }

    public static class Retrieval {
        private int bm25TopK = 50;
        private int denseTopK = 50;
        private int graphTopK = 20;
        private int fusionK = 60;
        private int rerankTopN = 50;
        private int finalTopK = 5;
        private int pathTimeoutMs = 2000;
        private boolean rewriteEnabled = false;
        private boolean hydeEnabled = false;
        private boolean contextualRewriteEnabled = true;
        private double insufficientEvidenceThreshold = 0.35;
        private boolean strictModelCheck = false;
        private int graphExpandHops = 1;
        private int maxQueryLength = 1000;
        private int maxChunksPerSection = 2;

        public int getBm25TopK() { return bm25TopK; }
        public void setBm25TopK(int bm25TopK) { this.bm25TopK = bm25TopK; }
        public int getDenseTopK() { return denseTopK; }
        public void setDenseTopK(int denseTopK) { this.denseTopK = denseTopK; }
        public int getGraphTopK() { return graphTopK; }
        public void setGraphTopK(int graphTopK) { this.graphTopK = graphTopK; }
        public int getFusionK() { return fusionK; }
        public void setFusionK(int fusionK) { this.fusionK = fusionK; }
        public int getRerankTopN() { return rerankTopN; }
        public void setRerankTopN(int rerankTopN) { this.rerankTopN = rerankTopN; }
        public int getFinalTopK() { return finalTopK; }
        public void setFinalTopK(int finalTopK) { this.finalTopK = finalTopK; }
        public int getPathTimeoutMs() { return pathTimeoutMs; }
        public void setPathTimeoutMs(int pathTimeoutMs) { this.pathTimeoutMs = pathTimeoutMs; }
        public boolean isRewriteEnabled() { return rewriteEnabled; }
        public void setRewriteEnabled(boolean rewriteEnabled) { this.rewriteEnabled = rewriteEnabled; }
        public boolean isHydeEnabled() { return hydeEnabled; }
        public void setHydeEnabled(boolean hydeEnabled) { this.hydeEnabled = hydeEnabled; }
        public boolean isContextualRewriteEnabled() { return contextualRewriteEnabled; }
        public void setContextualRewriteEnabled(boolean contextualRewriteEnabled) { this.contextualRewriteEnabled = contextualRewriteEnabled; }
        public double getInsufficientEvidenceThreshold() { return insufficientEvidenceThreshold; }
        public void setInsufficientEvidenceThreshold(double insufficientEvidenceThreshold) { this.insufficientEvidenceThreshold = insufficientEvidenceThreshold; }
        public boolean isStrictModelCheck() { return strictModelCheck; }
        public void setStrictModelCheck(boolean strictModelCheck) { this.strictModelCheck = strictModelCheck; }
        public int getGraphExpandHops() { return graphExpandHops; }
        public void setGraphExpandHops(int graphExpandHops) { this.graphExpandHops = graphExpandHops; }
        public int getMaxQueryLength() { return maxQueryLength; }
        public void setMaxQueryLength(int maxQueryLength) { this.maxQueryLength = maxQueryLength; }
        public int getMaxChunksPerSection() { return maxChunksPerSection; }
        public void setMaxChunksPerSection(int maxChunksPerSection) { this.maxChunksPerSection = maxChunksPerSection; }
    }

    public static class Cache {
        private Duration queryTtl = Duration.ofSeconds(300);
        private Duration chunkTtl = Duration.ofSeconds(3600);
        private int localMaxEntries = 10000;

        public Duration getQueryTtl() { return queryTtl; }
        public void setQueryTtl(Duration queryTtl) { this.queryTtl = queryTtl; }
        public Duration getChunkTtl() { return chunkTtl; }
        public void setChunkTtl(Duration chunkTtl) { this.chunkTtl = chunkTtl; }
        public int getLocalMaxEntries() { return localMaxEntries; }
        public void setLocalMaxEntries(int localMaxEntries) { this.localMaxEntries = localMaxEntries; }
    }

    public static class Session {
        private int maxContextTokens = 8000;
        private int retainTurns = 3;

        public int getMaxContextTokens() { return maxContextTokens; }
        public void setMaxContextTokens(int maxContextTokens) { this.maxContextTokens = maxContextTokens; }
        public int getRetainTurns() { return retainTurns; }
        public void setRetainTurns(int retainTurns) { this.retainTurns = retainTurns; }
    }

    public static class Graph {
        private int maxHops = 3;
        private int evalSampleSize = 100;
        private double confidenceThreshold = 0.6;
        private boolean modelChannelEnabled = false;
        private boolean syncEnabled = true;
        /** 图谱模型通道独立模型配置；provider 为空时回退到 kb.model.generation。 */
        private ModelProps model = new ModelProps();

        public boolean isSyncEnabled() { return syncEnabled; }
        public void setSyncEnabled(boolean syncEnabled) { this.syncEnabled = syncEnabled; }
        public int getMaxHops() { return maxHops; }
        public void setMaxHops(int maxHops) { this.maxHops = maxHops; }
        public int getEvalSampleSize() { return evalSampleSize; }
        public void setEvalSampleSize(int evalSampleSize) { this.evalSampleSize = evalSampleSize; }
        public double getConfidenceThreshold() { return confidenceThreshold; }
        public void setConfidenceThreshold(double confidenceThreshold) { this.confidenceThreshold = confidenceThreshold; }
        public boolean isModelChannelEnabled() { return modelChannelEnabled; }
        public void setModelChannelEnabled(boolean modelChannelEnabled) { this.modelChannelEnabled = modelChannelEnabled; }
        public ModelProps getModel() { return model; }
        public void setModel(ModelProps model) { this.model = model; }
    }

    public static class ModelProps {
        private String kind = "";
        private String provider = "local";
        private String name;
        private String version = "1";
        private String baseUrl = "";
        private String apiKey = "";
        private int dimensions = 384;
        private int batchSize = 20;
        private Duration timeout = Duration.ofSeconds(30);
        private Duration streamTimeout = Duration.ofMinutes(5);
        private int retries = 2;
        private double cbFailureRate = 0.5;
        private int cbOpenSeconds = 30;
        private double priceInputPer1k = 0;
        private double priceOutputPer1k = 0;
        private double temperature = 0.1;
        private String endpoint = "";

        public String effectiveName() {
            if (isLocal()) {
                return switch (kind == null ? "" : kind) {
                    case "embedding" -> "local-hash-embed";
                    case "rerank" -> "local-rerank";
                    case "generation" -> "local-extractive";
                    default -> "local-" + (kind == null || kind.isBlank() ? "model" : kind);
                };
            }
            return name;
        }

        public String versionTag() {
            return effectiveName() + "@" + version;
        }

        public boolean isLocal() {
            return provider == null || provider.isBlank() || "local".equalsIgnoreCase(provider);
        }

        public String getKind() { return kind; }
        public void setKind(String kind) { this.kind = kind; }
        public Duration getStreamTimeout() { return streamTimeout; }
        public void setStreamTimeout(Duration streamTimeout) { this.streamTimeout = streamTimeout; }

        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getVersion() { return version; }
        public void setVersion(String version) { this.version = version; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public int getDimensions() { return dimensions; }
        public void setDimensions(int dimensions) { this.dimensions = dimensions; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public Duration getTimeout() { return timeout; }
        public void setTimeout(Duration timeout) { this.timeout = timeout; }
        public int getRetries() { return retries; }
        public void setRetries(int retries) { this.retries = retries; }
        public double getCbFailureRate() { return cbFailureRate; }
        public void setCbFailureRate(double cbFailureRate) { this.cbFailureRate = cbFailureRate; }
        public int getCbOpenSeconds() { return cbOpenSeconds; }
        public void setCbOpenSeconds(int cbOpenSeconds) { this.cbOpenSeconds = cbOpenSeconds; }
        public double getPriceInputPer1k() { return priceInputPer1k; }
        public void setPriceInputPer1k(double priceInputPer1k) { this.priceInputPer1k = priceInputPer1k; }
        public double getPriceOutputPer1k() { return priceOutputPer1k; }
        public void setPriceOutputPer1k(double priceOutputPer1k) { this.priceOutputPer1k = priceOutputPer1k; }
        public double getTemperature() { return temperature; }
        public void setTemperature(double temperature) { this.temperature = temperature; }
        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
    }

    public static class Eval {
        private int k = 10;
        private String defaultSetVersion = "v1";
        private int formatRetries = 2;
        private double humanSampleRatio = 0.2;
        private int humanSampleMin = 20;
        private Gate gate = new Gate();

        public int getK() { return k; }
        public void setK(int k) { this.k = k; }
        public String getDefaultSetVersion() { return defaultSetVersion; }
        public void setDefaultSetVersion(String defaultSetVersion) { this.defaultSetVersion = defaultSetVersion; }
        public int getFormatRetries() { return formatRetries; }
        public void setFormatRetries(int formatRetries) { this.formatRetries = formatRetries; }
        public double getHumanSampleRatio() { return humanSampleRatio; }
        public void setHumanSampleRatio(double humanSampleRatio) { this.humanSampleRatio = humanSampleRatio; }
        public int getHumanSampleMin() { return humanSampleMin; }
        public void setHumanSampleMin(int humanSampleMin) { this.humanSampleMin = humanSampleMin; }
        public Gate getGate() { return gate; }
        public void setGate(Gate gate) { this.gate = gate; }

        public static class Gate {
            private double minRecallAtK = 0.80;
            private double minFaithfulness = 0.75;
            private double minCitationAccuracy = 0.85;
            private double maxRegressionRate = 0.10;
            private int minApplicableQuestions = 3;

            public int getMinApplicableQuestions() { return minApplicableQuestions; }
            public void setMinApplicableQuestions(int minApplicableQuestions) { this.minApplicableQuestions = minApplicableQuestions; }
            public double getMinRecallAtK() { return minRecallAtK; }
            public void setMinRecallAtK(double minRecallAtK) { this.minRecallAtK = minRecallAtK; }
            public double getMinFaithfulness() { return minFaithfulness; }
            public void setMinFaithfulness(double minFaithfulness) { this.minFaithfulness = minFaithfulness; }
            public double getMinCitationAccuracy() { return minCitationAccuracy; }
            public void setMinCitationAccuracy(double minCitationAccuracy) { this.minCitationAccuracy = minCitationAccuracy; }
            public double getMaxRegressionRate() { return maxRegressionRate; }
            public void setMaxRegressionRate(double maxRegressionRate) { this.maxRegressionRate = maxRegressionRate; }
        }
    }

    public static class Deploy {
        private Duration grayEvaluateWindow = Duration.ofMinutes(15);
        private Duration grayCheckInterval = Duration.ofSeconds(60);
        private double grayMinHitRate = 0.80;
        private double grayMaxAvgLatencyMs = 8000;
        private double grayMinCitationAccuracy = 0.85;
        private double grayMaxNegativeFeedbackRate = 0.10;

        public Duration getGrayEvaluateWindow() { return grayEvaluateWindow; }
        public void setGrayEvaluateWindow(Duration grayEvaluateWindow) { this.grayEvaluateWindow = grayEvaluateWindow; }
        public Duration getGrayCheckInterval() { return grayCheckInterval; }
        public void setGrayCheckInterval(Duration grayCheckInterval) { this.grayCheckInterval = grayCheckInterval; }
        public double getGrayMinHitRate() { return grayMinHitRate; }
        public void setGrayMinHitRate(double grayMinHitRate) { this.grayMinHitRate = grayMinHitRate; }
        public double getGrayMaxAvgLatencyMs() { return grayMaxAvgLatencyMs; }
        public void setGrayMaxAvgLatencyMs(double grayMaxAvgLatencyMs) { this.grayMaxAvgLatencyMs = grayMaxAvgLatencyMs; }
        public double getGrayMinCitationAccuracy() { return grayMinCitationAccuracy; }
        public void setGrayMinCitationAccuracy(double grayMinCitationAccuracy) { this.grayMinCitationAccuracy = grayMinCitationAccuracy; }
        public double getGrayMaxNegativeFeedbackRate() { return grayMaxNegativeFeedbackRate; }
        public void setGrayMaxNegativeFeedbackRate(double grayMaxNegativeFeedbackRate) { this.grayMaxNegativeFeedbackRate = grayMaxNegativeFeedbackRate; }
    }

    public static class Reconcile {
        private boolean enabled = true;
        private Duration interval = Duration.ofHours(1);

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public Duration getInterval() { return interval; }
        public void setInterval(Duration interval) { this.interval = interval; }
    }

    public static class Observability {
        private Alerts alerts = new Alerts();

        public Alerts getAlerts() { return alerts; }
        public void setAlerts(Alerts alerts) { this.alerts = alerts; }

        public static class Alerts {
            private double indexLagSeconds = 300;
            private double sourceToQueueLagSeconds = 60;
            private double queueToIndexLagSeconds = 300;
            private double failedUpdates5m = 10;
            private double dlqSize = 0;
            private double staleDocsCount = 0;
            private double indexSuccessRateMin = 0.99;
            private double partialIndexCount = 0;
            private double aclMismatchCount = 0;
            private double retrievalHitRateMin = 0.80;
            private double answerLatencyP99Ms = 8000;
            private double firstTokenP95Ms = 2000;
            private double citationAccuracyMin = 0.85;
            private double negativeFeedbackRateMax = 0.10;

            public double getIndexLagSeconds() { return indexLagSeconds; }
            public void setIndexLagSeconds(double indexLagSeconds) { this.indexLagSeconds = indexLagSeconds; }
            public double getSourceToQueueLagSeconds() { return sourceToQueueLagSeconds; }
            public void setSourceToQueueLagSeconds(double sourceToQueueLagSeconds) { this.sourceToQueueLagSeconds = sourceToQueueLagSeconds; }
            public double getQueueToIndexLagSeconds() { return queueToIndexLagSeconds; }
            public void setQueueToIndexLagSeconds(double queueToIndexLagSeconds) { this.queueToIndexLagSeconds = queueToIndexLagSeconds; }
            public double getFailedUpdates5m() { return failedUpdates5m; }
            public void setFailedUpdates5m(double failedUpdates5m) { this.failedUpdates5m = failedUpdates5m; }
            public double getDlqSize() { return dlqSize; }
            public void setDlqSize(double dlqSize) { this.dlqSize = dlqSize; }
            public double getStaleDocsCount() { return staleDocsCount; }
            public void setStaleDocsCount(double staleDocsCount) { this.staleDocsCount = staleDocsCount; }
            public double getIndexSuccessRateMin() { return indexSuccessRateMin; }
            public void setIndexSuccessRateMin(double indexSuccessRateMin) { this.indexSuccessRateMin = indexSuccessRateMin; }
            public double getPartialIndexCount() { return partialIndexCount; }
            public void setPartialIndexCount(double partialIndexCount) { this.partialIndexCount = partialIndexCount; }
            public double getAclMismatchCount() { return aclMismatchCount; }
            public void setAclMismatchCount(double aclMismatchCount) { this.aclMismatchCount = aclMismatchCount; }
            public double getRetrievalHitRateMin() { return retrievalHitRateMin; }
            public void setRetrievalHitRateMin(double retrievalHitRateMin) { this.retrievalHitRateMin = retrievalHitRateMin; }
            public double getAnswerLatencyP99Ms() { return answerLatencyP99Ms; }
            public void setAnswerLatencyP99Ms(double answerLatencyP99Ms) { this.answerLatencyP99Ms = answerLatencyP99Ms; }
            public double getFirstTokenP95Ms() { return firstTokenP95Ms; }
            public void setFirstTokenP95Ms(double firstTokenP95Ms) { this.firstTokenP95Ms = firstTokenP95Ms; }
            public double getCitationAccuracyMin() { return citationAccuracyMin; }
            public void setCitationAccuracyMin(double citationAccuracyMin) { this.citationAccuracyMin = citationAccuracyMin; }
            public double getNegativeFeedbackRateMax() { return negativeFeedbackRateMax; }
            public void setNegativeFeedbackRateMax(double negativeFeedbackRateMax) { this.negativeFeedbackRateMax = negativeFeedbackRateMax; }
        }
    }

    public static class Security {
        private int promptMaxChars = 8000;
        private int maxUploadFilenameLength = 255;
        private List<String> sensitiveFields = new ArrayList<>(List.of("password", "secret", "apiKey", "token"));
        /** 可选的共享密钥，服务只通过网关访问时校验 X-Gateway-Secret。 */
        private String gatewaySecret = "";
        private String metricsToken = "";
        private Duration sessionTtl = Duration.ofHours(8);

        public String getGatewaySecret() { return gatewaySecret; }
        public void setGatewaySecret(String gatewaySecret) { this.gatewaySecret = gatewaySecret; }
        public String getMetricsToken() { return metricsToken; }
        public void setMetricsToken(String metricsToken) { this.metricsToken = metricsToken; }
        public Duration getSessionTtl() { return sessionTtl; }
        public void setSessionTtl(Duration sessionTtl) { this.sessionTtl = sessionTtl; }

        public int getPromptMaxChars() { return promptMaxChars; }
        public void setPromptMaxChars(int promptMaxChars) { this.promptMaxChars = promptMaxChars; }
        public int getMaxUploadFilenameLength() { return maxUploadFilenameLength; }
        public void setMaxUploadFilenameLength(int maxUploadFilenameLength) { this.maxUploadFilenameLength = maxUploadFilenameLength; }
        public List<String> getSensitiveFields() { return sensitiveFields; }
        public void setSensitiveFields(List<String> sensitiveFields) { this.sensitiveFields = sensitiveFields; }
    }
}
