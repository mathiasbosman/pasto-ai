package be.pasto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("pasto")
record VoiceSettings(
        @NotBlank String model, @NotBlank String voice, String transcription, @NotBlank String instructions,
        @Min(30) @Max(3600) int maxSeconds, @Min(15) @Max(3600) int idleSeconds,
        @Min(1) @Max(100) int startsPerHour) {}
