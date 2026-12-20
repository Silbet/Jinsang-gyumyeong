package com.jinsang.auth;

/** An explicitly configured mail adapter receives the recipient and short-lived reset URL. */
interface PasswordResetDelivery {
    void send(String recipient, String resetUrl);
}
