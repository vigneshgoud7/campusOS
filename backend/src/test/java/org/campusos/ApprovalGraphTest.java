package org.campusos;

import java.util.ArrayList;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.campusos.workflow.ApprovalGraph;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class ApprovalGraphTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Property(tries = 80)
    void linearGraphsTerminateAndBackEdgesFail(@ForAll @IntRange(min=1,max=80) int length,
                                               @ForAll @IntRange(min=0,max=79) int index) {
        var nodes = new ArrayList<ApprovalGraph.Node>();
        var edges = new ArrayList<ApprovalGraph.Edge>();
        for (int i=0; i<=length+1; i++) {
            String type = i==0 ? "START" : i==length+1 ? "END" : "ACTION";
            nodes.add(new ApprovalGraph.Node("n"+i,type,null,null,"COMPLETE",null,null,null));
            if (i>0) edges.add(new ApprovalGraph.Edge("n"+(i-1),"n"+i,null));
        }
        assertThat(ApprovalGraph.requireValid(new ApprovalGraph.Document(nodes,edges)).nodes()).hasSize(length+2);
        edges.set(length,new ApprovalGraph.Edge("n"+length,"n"+(1+index%length),null));
        assertThatThrownBy(()->ApprovalGraph.requireValid(new ApprovalGraph.Document(nodes,edges)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void conditionRequiresBothBranchesAndUsesTypedInputs() {
        var root=JSON.readTree("""
                {"nodes":[{"id":"s","type":"START"},{"id":"c","type":"CONDITION","field":"purpose","op":"EQ","value":"lab"},
                {"id":"a","type":"END"},{"id":"b","type":"END"}],
                "edges":[{"from":"s","to":"c"},{"from":"c","to":"a","when":"MATCH"},{"from":"c","to":"b","when":"ELSE"}]}
                """);
        var graph=ApprovalGraph.read(root);
        assertThat(ApprovalGraph.successor(graph,"c",JSON.readTree("{\"purpose\":\"lab\"}"))).isEqualTo("a");
        assertThat(ApprovalGraph.successor(graph,"c",JSON.readTree("{}"))).isEqualTo("b");
        for (String invalid : List.of(root.toString().replace("ELSE","MATCH"),
                root.toString().replace("\"lab\"","true"), root.toString().replace("\"b\",\"type\"","\"a\",\"type\""),
                ApprovalGraph.DEFAULT.replace("FACULTY","UNKNOWN"), ApprovalGraph.DEFAULT.replace("\"FACULTY\"","null"))) {
            assertThatThrownBy(()->ApprovalGraph.read(JSON.readTree(invalid))).isInstanceOf(ResponseStatusException.class);
        }
    }
}
