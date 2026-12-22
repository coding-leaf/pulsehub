package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Email String email,
        @NotBlank
        @Size(min = 8, max = 72)
        @Pattern(
                regexp = "^(?=.*[A-Za-z])(?=.*\\d).{8,72}$",
                message = "must be 8-72 characters and include at least one letter and one digit"
        )
        String password,
        @JsonProperty("display_name") @Size(max = 40) String displayName,
        @JsonProperty("email_code") @NotBlank @Pattern(regexp = "\\d{6}", message = "must be a 6-digit code") String emailCode,
        @JsonProperty("turnstile_token") @Size(max = 2048) String turnstileToken
) {
}
