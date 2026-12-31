package com.example.kb.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class EntityServiceTest {

    @Test
    void infersReadableTypesFromCommonNames() {
        assertEquals("SERVICE", EntityService.inferType("订单服务"));
        assertEquals("SERVICE", EntityService.inferType("API Gateway"));
        assertEquals("DATABASE", EntityService.inferType("MySQL 数据库"));
        assertEquals("TECHNOLOGY", EntityService.inferType("Spring 框架"));
        assertEquals("DOCUMENT", EntityService.inferType("差旅制度手册"));
        assertEquals("ROLE", EntityService.inferType("面试官角色"));
        assertEquals("UNKNOWN", EntityService.inferType("A1B2"));
        assertEquals("CONCEPT", EntityService.inferType("隐式类型转换"));
        assertEquals("UNKNOWN", EntityService.inferType(""));
    }
}
