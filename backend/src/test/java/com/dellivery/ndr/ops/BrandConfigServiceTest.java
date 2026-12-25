package com.dellivery.ndr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.server.ResponseStatusException;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import(BrandConfigService.class)
class BrandConfigServiceTest {

    @Autowired BrandConfigService service;
    @Autowired TestEntityManager entityManager;

    @Test
    void seededBrandsAllowEverything() {
        assertThat(service.list())
                .extracting(BrandConfigService.BrandConfigDto::brand)
                .containsExactlyInAnyOrder("Wakefit", "boAt", "Mamaearth", "Bewakoof", "Plum", "Snitch");
        assertThat(service.list()).allSatisfy(config -> {
            assertThat(config.allowedActions()).isEqualTo(BrandConfigService.ACTIONS);
            assertThat(config.languages()).isEqualTo(BrandConfigService.LANGUAGES);
            assertThat(config.tone()).isIn(BrandConfigService.TONES);
        });
        assertThat(service.getForBrand("Wakefit").tone()).isEqualTo("formal");
    }

    @Test
    void unknownBrandGetsTheDefaultWithoutBeingStored() {
        assertThat(service.getForBrand("Nobody")).isEqualTo(new BrandConfigService.BrandConfigDto(
                "Nobody", "friendly", BrandConfigService.ACTIONS, BrandConfigService.LANGUAGES, null));
        assertThat(service.list()).hasSize(6);
    }

    @Test
    void updatePersistsForExistingAndNewBrands() {
        for (String brand : List.of("Plum", "NewCo")) {
            service.update(brand, request("concise", List.of("rto"), List.of("hi")));
        }
        entityManager.clear();

        for (String brand : List.of("Plum", "NewCo")) {
            BrandConfigService.BrandConfigDto saved = service.getForBrand(brand);
            assertThat(saved.tone()).isEqualTo("concise");
            assertThat(saved.allowedActions()).containsExactly("rto");
            assertThat(saved.languages()).containsExactly("hi");
            assertThat(saved.updatedAt()).isNotNull();
        }
    }

    @Test
    void emptyOrUnknownValuesAreRejected() {
        for (BrandConfigService.BrandConfigRequest bad : List.of(
                request("loud", List.of("rto"), List.of("en")),
                request("formal", List.of(), List.of("en")),
                request("formal", List.of("rto"), List.of("fr")))) {
            assertThatThrownBy(() -> service.update("Plum", bad)).isInstanceOf(ResponseStatusException.class);
        }
    }

    private static BrandConfigService.BrandConfigRequest request(
            String tone, List<String> actions, List<String> languages) {
        return new BrandConfigService.BrandConfigRequest(tone, actions, languages);
    }
}
