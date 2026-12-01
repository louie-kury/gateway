package com.example.gateway.config;

import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
class ServiceApiDocsCatalog {

	private static final Pattern SERVICE_ID = Pattern.compile("[a-z][a-z0-9]*(?:-[a-z0-9]+)*-service");
	private final DiscoveryClient discoveryClient;

	ServiceApiDocsCatalog(DiscoveryClient discoveryClient) {
		this.discoveryClient = discoveryClient;
	}

	List<String> serviceIds() {
		return discoveryClient.getServices().stream()
				.map(service -> service.toLowerCase(Locale.ROOT))
				.filter(service -> SERVICE_ID.matcher(service).matches())
				.distinct()
				.sorted()
				.toList();
	}
}
