package com.ramaking.demo;

import com.ramaking.demo.DemoApplication;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ArchitectureTest {

    @Test
    void verifiesModularity() {
        ApplicationModules.of(DemoApplication.class).verify();
    }
}
