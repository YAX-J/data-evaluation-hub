package com.hub.core.spi;

import com.hub.core.model.DataSample;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** Business boundary for sample preparation and fingerprint verification. */
public interface DataSampleFactory {
    /** Returns a new normalized sample with a fingerprint, rejecting a conflicting supplied fingerprint. */
    DataSample create(@NotNull @Valid DataSample source);

    /** Rejects missing or mismatching fingerprints before downstream processing or cache lookup. */
    void verify(@NotNull @Valid DataSample sample);
}
