package com.dellivery.ndr.tms;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** {@code status} is only returned by the single-AWB lookup, so it is null in list pages. */
public record NdrItem(
        String ndr_id,
        String awb,
        String brand,
        String reason_code,
        String courier_remark,
        Integer attempt_no,
        Instant attempted_at,
        String payment_mode,
        BigDecimal cod_amount,
        Customer customer,
        Address address,
        List<Item> items,
        String status) {

    public record Customer(String name, String phone, String preferred_language) {}

    public record Item(String sku, String name, Integer qty) {}
}
