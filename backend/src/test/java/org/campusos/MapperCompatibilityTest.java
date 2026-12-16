package org.campusos;

import org.junit.jupiter.api.Test;
import org.mapstruct.Mapper;
import org.mapstruct.factory.Mappers;
import static org.assertj.core.api.Assertions.assertThat;

class MapperCompatibilityTest {
    record Input(String name) {}
    record Output(String name) {}

    @Mapper
    interface ProbeMapper {
        Output map(Input input);
    }

    @Test
    void generatesARecordMapperOnTheBuildJdk() {
        assertThat(Mappers.getMapper(ProbeMapper.class).map(new Input("CampusOS")))
                .isEqualTo(new Output("CampusOS"));
    }
}
