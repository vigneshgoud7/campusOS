package org.campusos;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModuleBoundariesTest {
    @Test
    void applicationModulesHaveValidDependencies() {
        ApplicationModules.of(CampusOsApplication.class).verify();
    }
}
