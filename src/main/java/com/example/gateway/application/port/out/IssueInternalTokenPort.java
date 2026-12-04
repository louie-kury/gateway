package com.example.gateway.application.port.out;

public interface IssueInternalTokenPort {

    String issueInternalToken(String accountId, String targetService);
}
