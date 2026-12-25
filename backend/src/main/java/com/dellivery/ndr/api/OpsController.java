package com.dellivery.ndr.api;

import com.dellivery.ndr.ops.BrandConfigService;
import com.dellivery.ndr.ops.OpsDtos;
import com.dellivery.ndr.ops.OpsService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Ops console API. Unauthenticated: it serves customer data, so do not expose it publicly. */
@RestController
@RequestMapping("/api/ops")
public class OpsController {

    private final OpsService ops;

    private final BrandConfigService brands;

    public OpsController(OpsService ops, BrandConfigService brands) {
        this.ops = ops;
        this.brands = brands;
    }

    @GetMapping("/brands")
    public List<BrandConfigService.BrandConfigDto> brands() {
        return brands.list();
    }

    // The global CORS mapping allows only GET and POST, and the Vite dev proxy makes this a cross-origin call.
    @CrossOrigin(origins = "http://localhost:5173", methods = RequestMethod.PUT)
    @PutMapping("/brands/{brand}")
    public BrandConfigService.BrandConfigDto updateBrand(
            @PathVariable String brand, @RequestBody BrandConfigService.BrandConfigRequest request) {
        return brands.update(brand, request);
    }

    @GetMapping("/conversations")
    public List<OpsDtos.ConversationSummary> list(
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String reason,
            @RequestParam(required = false) String brand,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) Boolean takeover,
            @RequestParam(required = false) String q) {
        return ops.list(state, reason, brand, language, takeover, q);
    }

    @GetMapping("/conversations/{id}")
    public OpsDtos.ConversationDetail detail(@PathVariable String id) {
        return ops.detail(id);
    }

    /** What the PII scrubber leaves of this conversation. Read-only: no model or TMS call. */
    @GetMapping("/conversations/{id}/masked-preview")
    public OpsService.MaskedPreview maskedPreview(@PathVariable String id) {
        return ops.maskedPreview(id);
    }

    @PostMapping("/conversations/{id}/takeover")
    public OpsDtos.ConversationDetail takeover(
            @PathVariable String id, @RequestBody OpsDtos.TakeoverRequest request) {
        if (request.takeover() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "takeover is required");
        }
        return ops.takeover(id, request.takeover());
    }

    @PostMapping("/conversations/{id}/reply")
    public OpsDtos.ConversationDetail reply(@PathVariable String id, @RequestBody OpsDtos.TextRequest request) {
        return ops.reply(id, request.text());
    }

    @GetMapping("/metrics")
    public OpsDtos.Metrics metrics() {
        return ops.metrics();
    }
}
