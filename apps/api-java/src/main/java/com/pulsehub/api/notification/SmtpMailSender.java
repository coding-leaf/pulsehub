package com.pulsehub.api.notification;

import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.security.SecretBox;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lightweight zero-external-dependency SMTP {@link MailSender} activated only when {@code SMTP_HOST} is set.
 * Supports implicit TLS on port 465 and automatic STARTTLS upgrade on non-465 ports (e.g. 587).
 */
public class SmtpMailSender implements MailSender {

    private static final Logger log = LoggerFactory.getLogger(SmtpMailSender.class);
    private static final int TIMEOUT_MS = 5_000;

    private final PulseHubProperties properties;

    public SmtpMailSender(PulseHubProperties properties) {
        this.properties = properties;
    }

    @Override
    public MailSendResult send(MailMessage message) {
        PulseHubProperties.SmtpProperties smtp = properties.smtp();
        String maskedTo = SecretBox.maskTarget("email", message.to());
        Socket socket = null;
        try {
            socket = openSocket(smtp);
            socket.setSoTimeout(TIMEOUT_MS);
            BufferedReader reader = createReader(socket);
            BufferedWriter writer = createWriter(socket);

            expectCode(reader, 220);
            String ehloResponse = sendCommand(writer, reader, "EHLO pulsehub.local", 250);

            if (smtp.port() != 465 && ehloResponse.toUpperCase(Locale.ROOT).contains("STARTTLS")) {
                sendCommand(writer, reader, "STARTTLS", 220);
                SSLSocket tlsSocket = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                        .createSocket(socket, smtp.host(), smtp.port(), true);
                tlsSocket.setSoTimeout(TIMEOUT_MS);
                tlsSocket.startHandshake();
                socket = tlsSocket;
                reader = createReader(socket);
                writer = createWriter(socket);
                sendCommand(writer, reader, "EHLO pulsehub.local", 250);
            }

            if (smtp.user() != null && !smtp.user().isBlank()) {
                sendCommand(writer, reader, "AUTH LOGIN", 334);
                sendCommand(writer, reader, encodeB64(smtp.user()), 334);
                sendCommand(writer, reader, encodeB64(smtp.pass() != null ? smtp.pass() : ""), 235);
            }

            sendCommand(writer, reader, "MAIL FROM:<" + sanitizeHeader(smtp.from()) + ">", 250);
            sendCommand(writer, reader, "RCPT TO:<" + sanitizeHeader(message.to()) + ">", 250);
            sendCommand(writer, reader, "DATA", 354);

            String subject = sanitizeHeader(message.subject());
            StringBuilder payload = new StringBuilder();
            payload.append("From: PulseHub <").append(sanitizeHeader(smtp.from())).append(">\r\n");
            payload.append("To: <").append(sanitizeHeader(message.to())).append(">\r\n");
            payload.append("Subject: =?UTF-8?B?").append(encodeB64(subject)).append("?=\r\n");
            payload.append("Content-Type: text/plain; charset=UTF-8\r\n\r\n");
            payload.append(message.textBody() != null ? message.textBody().replace("\n.", "\n..") : "");
            payload.append("\r\n.\r\n");

            writer.write(payload.toString());
            writer.flush();
            expectCode(reader, 250);
            sendCommand(writer, reader, "QUIT", 221);

            log.info("SMTP email delivered to={}", maskedTo);
            return new MailSendResult(true, "delivered via SMTP");
        } catch (Exception ex) {
            log.warn("SMTP email delivery failed to={}: {}", maskedTo, ex.getMessage());
            return new MailSendResult(false, "smtp delivery failed: " + ex.getMessage());
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // Best-effort socket cleanup.
                }
            }
        }
    }

    private static BufferedReader createReader(Socket socket) throws IOException {
        return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    }

    private static BufferedWriter createWriter(Socket socket) throws IOException {
        return new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
    }

    private static Socket openSocket(PulseHubProperties.SmtpProperties smtp) throws IOException {
        if (smtp.port() == 465) {
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            Socket socket = factory.createSocket();
            socket.connect(new InetSocketAddress(smtp.host(), smtp.port()), TIMEOUT_MS);
            return socket;
        }
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(smtp.host(), smtp.port()), TIMEOUT_MS);
        return socket;
    }

    private static String sendCommand(BufferedWriter writer, BufferedReader reader, String cmd, int expectedCode)
            throws IOException {
        writer.write(cmd + "\r\n");
        writer.flush();
        return expectCode(reader, expectedCode);
    }

    private static String expectCode(BufferedReader reader, int expectedCode) throws IOException {
        String line;
        String lastLine = null;
        StringBuilder response = new StringBuilder();
        while ((line = reader.readLine()) != null) {
            lastLine = line;
            if (!response.isEmpty()) {
                response.append('\n');
            }
            response.append(line);
            if (line.length() < 4 || line.charAt(3) != '-') {
                break;
            }
        }
        if (lastLine == null || !lastLine.startsWith(String.valueOf(expectedCode))) {
            throw new IOException("unexpected SMTP response: " + lastLine);
        }
        return response.toString();
    }

    private static String encodeB64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sanitizeHeader(String value) {
        return value == null ? "" : value.replace("\r", "").replace("\n", "");
    }
}
