package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ResetPasswordRequest(
        @NotBlank @Email String email,
        @JsonProperty("email_code") @NotBlank @Pattern(regexp = "\\d{6}", message = "must be a 6-digit code") String emailCode,
        @JsonProperty("new_password") @NotBlank @Size(min = 8, max = 72) String newPassword,
        @JsonProperty("turnstile_token") @Size(max = 2048) String turnstileToken
) {
}
