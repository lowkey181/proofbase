package com.example.kb.domain;

/** 物化的 ACL 元素：{"principalType":"USER|ROLE","principalId":"...","permission":"READ|WRITE|ADMIN"}。 */
public record AclEntry(PrincipalType principalType, String principalId, Permission permission) {

    public String principalKey() {
        return principalType.name() + ":" + principalId;
    }
}
