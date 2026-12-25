package com.dellivery.ndr.ops;

import com.dellivery.ndr.tms.NdrItem;
import com.dellivery.ndr.tms.NdrPageResponse;
import com.dellivery.ndr.tms.TmsClient;
import com.dellivery.ndr.tms.TmsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Pulls open NDRs for the server's own tenant. Capped per cycle to leave TMS quota for everything else. */
@Service
@EnableScheduling
@ConditionalOnProperty(name = "app.poller.enabled", havingValue = "true")
public class NdrPollerService {

    private static final Logger log = LoggerFactory.getLogger(NdrPollerService.class);

    private final TmsClient tmsClient;
    private final OpsService ops;
    private final String apiKey;
    private final int maxPages;

    public NdrPollerService(
            TmsClient tmsClient,
            OpsService ops,
            @Value("${app.tms.api-key:}") String apiKey,
            @Value("${app.poller.max-pages:2}") int maxPages) {
        this.tmsClient = tmsClient;
        this.ops = ops;
        this.apiKey = apiKey;
        this.maxPages = maxPages;
    }

    @Scheduled(fixedDelayString = "${app.poller.interval-ms:60000}")
    public void poll() {
        if (apiKey.isBlank()) {
            log.warn("NDR poller is enabled but TMS_API_KEY is not set");
            return;
        }
        Integer page = 1;
        int contacted = 0;
        for (int fetched = 0; page != null && fetched < maxPages; fetched++) {
            NdrPageResponse response;
            try {
                response = tmsClient.fetchOpenNdrs(apiKey, page);
            } catch (TmsException e) {
                log.warn("NDR poll stopped at page {}: status {}", page, e.status());
                break;
            }
            for (NdrItem ndr : response.data()) {
                try {
                    if (ops.contactIfNew(ndr, apiKey)) {
                        contacted++;
                    }
                } catch (RuntimeException e) {
                    // The message may carry row values, so only the type is logged.
                    log.warn("Could not start AWB {}: {}", ndr.awb(), e.getClass().getName());
                }
            }
            page = response.next_page();
        }
        if (contacted > 0) {
            log.info("NDR poll contacted {} new shipment(s)", contacted);
        }
    }
}
