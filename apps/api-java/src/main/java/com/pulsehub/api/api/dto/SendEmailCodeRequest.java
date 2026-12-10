package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SendEmailCodeRequest(
        @NotBlank @Email String email,
        @NotBlank @Pattern(regexp = "register|reset_password", message = "must be register or reset_password") String purpose,
        @JsonProperty("turnstile_token") @Size(max = 2048) String turnstileToken
) {
}
