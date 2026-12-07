package com.skill.platform.gateway;

import com.skill.platform.gateway.remote.ServiceCircuitBreakers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("local")
class CBSnapshotTest {

    @Autowired
    private ServiceCircuitBreakers breakers;

    @Test
    void snapshot_empty_ok() {
        assertThat(breakers.snapshot()).isNotNull();
        breakers.record("snap-key", true);
        assertThat(breakers.snapshot()).anyMatch(m -> m.get("key").equals("snap-key"));
    }
}
