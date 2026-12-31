package com.example.kb.graph;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.kb.domain.RelationType;
import org.junit.jupiter.api.Test;

/** K-04 / K-05：关系方向符合 RelationType 语义；反向关系会被拒绝。 */
class DirectionValidatorTest {

    @Test
    void dependsOnDirection() {
        assertThat(DirectionValidator.valid("订单服务依赖支付网关。", "订单服务", "支付网关", RelationType.DEPENDS_ON)).isTrue();
        assertThat(DirectionValidator.valid("订单服务依赖支付网关。", "支付网关", "订单服务", RelationType.DEPENDS_ON)).isFalse();
        assertThat(DirectionValidator.valid("支付网关被订单服务依赖。", "订单服务", "支付网关", RelationType.DEPENDS_ON)).isTrue();
    }

    @Test
    void partOfAndBelongsToDirection() {
        assertThat(DirectionValidator.valid("支付网关是订单服务的一部分。", "支付网关", "订单服务", RelationType.PART_OF)).isTrue();
        assertThat(DirectionValidator.valid("支付网关是订单服务的一部分。", "订单服务", "支付网关", RelationType.PART_OF)).isFalse();
        assertThat(DirectionValidator.valid("订单服务属于交易系统。", "订单服务", "交易系统", RelationType.BELONGS_TO)).isTrue();
        assertThat(DirectionValidator.valid("订单服务属于交易系统。", "交易系统", "订单服务", RelationType.BELONGS_TO)).isFalse();
    }

    @Test
    void causesHandlesActiveAndPassiveVoice() {
        assertThat(DirectionValidator.valid("网络抖动导致支付超时。", "网络抖动", "支付超时", RelationType.CAUSES)).isTrue();
        assertThat(DirectionValidator.valid("网络抖动导致支付超时。", "支付超时", "网络抖动", RelationType.CAUSES)).isFalse();
        assertThat(DirectionValidator.valid("支付超时被网络抖动导致。", "网络抖动", "支付超时", RelationType.CAUSES)).isTrue();
        assertThat(DirectionValidator.valid("支付超时被网络抖动导致。", "支付超时", "网络抖动", RelationType.CAUSES)).isFalse();
    }

    @Test
    void definedAsDirection() {
        assertThat(DirectionValidator.valid("SLA 是指服务等级协议。", "SLA", "服务等级协议", RelationType.DEFINED_AS)).isTrue();
        assertThat(DirectionValidator.valid("SLA 是指服务等级协议。", "服务等级协议", "SLA", RelationType.DEFINED_AS)).isFalse();
    }
}
