package com.dellivery.ndr.tms;

import java.util.List;

public record NdrPageResponse(List<NdrItem> data, int page, int per_page, int total, Integer next_page) {}
