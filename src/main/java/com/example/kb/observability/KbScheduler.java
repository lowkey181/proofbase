package com.example.kb.observability;

import com.example.kb.config.KbProperties;
import com.example.kb.domain.Kb;
import com.example.kb.index.consistency.Reconciler;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.release.DeploymentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 定时任务：灰度指标评估（B-08）、定时对账（I-08）和死信巡检（O-04）。 */
@Component
public class KbScheduler {

    private static final Logger log = LoggerFactory.getLogger(KbScheduler.class);

    private final DeploymentService deploymentService;
    private final Reconciler reconciler;
    private final OpsService opsService;
    private final CatalogRepository catalog;
    private final KbProperties props;

    public KbScheduler(DeploymentService deploymentService, Reconciler reconciler, OpsService opsService,
                       CatalogRepository catalog, KbProperties props) {
        this.deploymentService = deploymentService;
        this.reconciler = reconciler;
        this.opsService = opsService;
        this.catalog = catalog;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${kb.deploy.gray-check-interval-ms:60000}", initialDelayString = "${kb.deploy.gray-check-interval-ms:60000}")
    public void evaluateGray() {
        try {
            for (Kb kb : catalog.listKbs()) {
                deploymentService.evaluateGray(kb.id());
            }
        } catch (Exception e) {
            log.debug("gray evaluation skipped: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${kb.reconcile.interval-ms:3600000}", initialDelayString = "${kb.reconcile.interval-ms:3600000}")
    public void scheduledReconcile() {
        if (!props.getReconcile().isEnabled()) {
            return;
        }
        try {
            if (!catalog.listKbs().isEmpty()) {
                reconciler.start(null, true);
            }
        } catch (Exception e) {
            log.debug("scheduled reconcile skipped: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${kb.observability.patrol-interval-ms:300000}", initialDelayString = "${kb.observability.patrol-interval-ms:300000}")
    public void deadLetterPatrol() {
        try {
            opsService.patrolDeadLetters();
        } catch (Exception e) {
            log.debug("dead-letter patrol skipped: {}", e.getMessage());
        }
    }
}
