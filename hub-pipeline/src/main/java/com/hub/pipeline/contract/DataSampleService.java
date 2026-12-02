package com.hub.pipeline.contract;

import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.DataSampleFactory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

@Service
@Validated
public class DataSampleService implements DataSampleFactory {
    @Override
    public DataSample create(DataSample source) {
        requireSample(source);
        Map<String, Object> normalized = CanonicalJson.snapshot(source.getPayload());
        String hash = fingerprint(source.getModality(), normalized);
        if (source.getContentHash() != null && !hash.equals(source.getContentHash())) {
            throw mismatch();
        }
        return new DataSample(source.getSampleId(), source.getModality(), source.getSplit(),
                source.getSourceLineage(), source.getTags(), normalized, hash);
    }

    @Override
    public void verify(DataSample sample) {
        requireSample(sample);
        if (sample.getContentHash() == null || !sample.getContentHash().equals(
                fingerprint(sample.getModality(), CanonicalJson.snapshot(sample.getPayload())))) {
            throw mismatch();
        }
    }

    private static String fingerprint(Modality modality, Map<String, Object> payload) {
        String input = "hub-sample-v1\n" + modality.name() + "\n" + CanonicalJson.canonical(payload);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", exception);
        }
    }

    private static void requireSample(DataSample sample) {
        if (sample == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "sample is required");
        }
    }

    private static HubException mismatch() {
        return new HubException(ErrorCode.CONTENT_HASH_MISMATCH, "Sample contentHash is missing or does not match its content");
    }
}
