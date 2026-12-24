package com.dellivery.ndr.tms;

/** {@code landmark} is absent from TMS responses until an address update sets one. */
public record Address(String line1, String landmark, String city, String pincode) {}
