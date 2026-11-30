package com.server;

import com.server.util.BusinessZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.TimeZone;

@SpringBootApplication
public class ServerApplication {

	private static final String HIKARI_ALIVE_BYPASS_MS = "com.zaxxer.hikari.aliveBypassWindowMs";
	private static final String HTTP_KEEPALIVE_S = "jdk.httpclient.keepalive.timeout";

	public static void main(String[] args) {
		// Business dates (bill numbers, "today" on bills and payments) follow
		// the shops' local time, not the server's clock — cloud hosts usually run on UTC,
		// which would date bills made between midnight and 5:30 AM to the previous day.
		TimeZone.setDefault(TimeZone.getTimeZone(BusinessZone.ZONE));
		// Hikari checks a pooled connection (an extra round trip to the database) before lending one
		// that sat idle over 0.5 s, which is nearly every request. Idle connections are checked in the
		// background every minute instead (spring.datasource.hikari.keepalive-time), so lend without
		// that check for a minute. A -Dcom.zaxxer.hikari.aliveBypassWindowMs flag wins.
		if (System.getProperty(HIKARI_ALIVE_BYPASS_MS) == null) System.setProperty(HIKARI_ALIVE_BYPASS_MS, "60000");
		// Java's HTTP clients (Cashfree, WhatsApp, storage...) keep an idle HTTP/1.1 connection for 20 minutes
		// by default; a network or the far end drops it silently far sooner, and the next call then waits out
		// its whole timeout. Reuse one for 30 s at most. Read once, before any client is made; a -D flag wins.
		if (System.getProperty(HTTP_KEEPALIVE_S) == null) System.setProperty(HTTP_KEEPALIVE_S, "30");
		SpringApplication.run(ServerApplication.class, args);
	}

}
