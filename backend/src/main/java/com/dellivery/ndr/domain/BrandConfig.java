package com.dellivery.ndr.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "brand_configs")
public class BrandConfig {

    @Id
    @Column(name = "brand", length = 100, nullable = false)
    private String brand;

    @Column(name = "tone", length = 32, nullable = false)
    private String tone;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "allowed_actions_json", nullable = false, columnDefinition = "JSON")
    private String allowedActionsJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "languages_json", nullable = false, columnDefinition = "JSON")
    private String languagesJson;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public String getBrand() {
        return brand;
    }

    public void setBrand(String brand) {
        this.brand = brand;
    }

    public String getTone() {
        return tone;
    }

    public void setTone(String tone) {
        this.tone = tone;
    }

    public String getAllowedActionsJson() {
        return allowedActionsJson;
    }

    public void setAllowedActionsJson(String allowedActionsJson) {
        this.allowedActionsJson = allowedActionsJson;
    }

    public String getLanguagesJson() {
        return languagesJson;
    }

    public void setLanguagesJson(String languagesJson) {
        this.languagesJson = languagesJson;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
