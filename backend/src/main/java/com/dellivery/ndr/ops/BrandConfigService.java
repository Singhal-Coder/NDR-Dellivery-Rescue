package com.dellivery.ndr.ops;

import com.dellivery.ndr.domain.BrandConfig;
import com.dellivery.ndr.repository.BrandConfigRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

/** Per-brand tone, allowed actions and languages. Read on every turn, so an edit applies from the next message. */
@Service
public class BrandConfigService {

    public static final List<String> TONES = List.of("formal", "friendly", "concise");
    public static final List<String> ACTIONS = List.of("reattempt", "address_update", "prepaid", "rto");
    public static final List<String> LANGUAGES = List.of("en", "hi", "hinglish", "ta");

    private static final String DEFAULT_TONE = "friendly";
    private static final int MAX_BRAND_LENGTH = 100;

    /** {@code updatedAt} is null for a brand that has no row. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record BrandConfigDto(
            String brand, String tone, List<String> allowedActions, List<String> languages, Instant updatedAt) {}

    @JsonNaming(SnakeCaseStrategy.class)
    public record BrandConfigRequest(String tone, List<String> allowedActions, List<String> languages) {}

    private final BrandConfigRepository configs;
    private final JsonMapper json = JsonMapper.builder().build();

    public BrandConfigService(BrandConfigRepository configs) {
        this.configs = configs;
    }

    public BrandConfigDto getForBrand(String brand) {
        return configs.findById(brand)
                .map(this::dto)
                .orElseGet(() -> new BrandConfigDto(brand, DEFAULT_TONE, ACTIONS, LANGUAGES, null));
    }

    public List<BrandConfigDto> list() {
        return configs.findAll(Sort.by("brand")).stream().map(this::dto).toList();
    }

    /** @throws ResponseStatusException 400 if a value is missing, empty or unknown */
    public BrandConfigDto update(String brand, BrandConfigRequest request) {
        if (brand.isBlank() || brand.length() > MAX_BRAND_LENGTH) {
            throw badRequest("brand must be 1 to " + MAX_BRAND_LENGTH + " characters");
        }
        if (request.tone() == null || !TONES.contains(request.tone())) {
            throw badRequest("tone must be one of " + TONES);
        }
        List<String> actions = subset("allowed_actions", request.allowedActions(), ACTIONS);
        List<String> languages = subset("languages", request.languages(), LANGUAGES);

        BrandConfig config = configs.findById(brand).orElseGet(BrandConfig::new);
        config.setBrand(brand);
        config.setTone(request.tone());
        config.setAllowedActionsJson(json.writeValueAsString(actions));
        config.setLanguagesJson(json.writeValueAsString(languages));
        return dto(configs.saveAndFlush(config));
    }

    /** Deduplicated and in canonical order. */
    private static List<String> subset(String field, List<String> values, List<String> known) {
        if (values == null || values.isEmpty() || !values.stream().allMatch(v -> v != null && known.contains(v))) {
            throw badRequest(field + " must be a non-empty subset of " + known);
        }
        return known.stream().filter(values::contains).toList();
    }

    private BrandConfigDto dto(BrandConfig config) {
        return new BrandConfigDto(
                config.getBrand(),
                config.getTone(),
                strings(config.getAllowedActionsJson()),
                strings(config.getLanguagesJson()),
                config.getUpdatedAt());
    }

    private List<String> strings(String array) {
        return List.of(json.readValue(array, String[].class));
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
