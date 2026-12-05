package com.example.gateway.application.port.in;

public interface AuthenticateAuthServiceUseCase {

    String authenticate(String serviceKey, String scope);
}
