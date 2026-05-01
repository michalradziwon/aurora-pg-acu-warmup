package com.aurorawarmup.session;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WrapperPluginConfigTest {

    @Test
    void auroraDefaultsHasFailover2AndEfm2() {
        WrapperPluginConfig c = WrapperPluginConfig.auroraDefaults();
        assertThat(c.plugins()).containsExactly("failover2", "efm2");
        assertThat(c.pluginsAsCsv()).isEqualTo("failover2,efm2");
        assertThat(c.extraProps()).isEmpty();
    }

    @Test
    void emptyHasNoPlugins() {
        WrapperPluginConfig c = WrapperPluginConfig.empty();
        assertThat(c.plugins()).isEmpty();
        assertThat(c.pluginsAsCsv()).isEmpty();
        assertThat(c.extraProps()).isEmpty();
    }

    @Test
    void fromCsvTrimsAndSplits() {
        WrapperPluginConfig c = WrapperPluginConfig.fromCsv("failover2, efm2 ,iam");
        assertThat(c.plugins()).containsExactly("failover2", "efm2", "iam");
    }

    @Test
    void fromCsvDropsEmptyTokens() {
        WrapperPluginConfig c = WrapperPluginConfig.fromCsv("failover2,,efm2,");
        assertThat(c.plugins()).containsExactly("failover2", "efm2");
    }

    @Test
    void fromCsvBlankOrNullYieldsEmpty() {
        assertThat(WrapperPluginConfig.fromCsv(null).plugins()).isEmpty();
        assertThat(WrapperPluginConfig.fromCsv("").plugins()).isEmpty();
        assertThat(WrapperPluginConfig.fromCsv("   ").plugins()).isEmpty();
    }

    @Test
    void withPropAddsImmutably() {
        WrapperPluginConfig base = WrapperPluginConfig.auroraDefaults();
        WrapperPluginConfig with = base.withProp("iamRegion", "us-west-2");
        assertThat(base.extraProps()).isEmpty();
        assertThat(with.extraProps()).containsEntry("iamRegion", "us-west-2");
        assertThat(with.plugins()).isEqualTo(base.plugins());
    }

    @Test
    void constructorIsExposedForExplicitConfig() {
        WrapperPluginConfig c = new WrapperPluginConfig(
                List.of("iam"), Map.of("iamRegion", "us-east-1"));
        assertThat(c.plugins()).containsExactly("iam");
        assertThat(c.extraProps()).containsEntry("iamRegion", "us-east-1");
    }

    @Test
    void withIamAddsPluginAndProps() {
        WrapperPluginConfig c = WrapperPluginConfig.auroraDefaults().withIam("us-west-2", null);
        assertThat(c.plugins()).contains("iam");
        assertThat(c.extraProps()).containsEntry("iamRegion", "us-west-2");
        assertThat(c.extraProps()).doesNotContainKey("iamHost");
    }

    @Test
    void withIamHostSetsHostProp() {
        WrapperPluginConfig c = WrapperPluginConfig.empty().withIam("us-east-1", "my-cluster.cluster-XYZ.rds.amazonaws.com");
        assertThat(c.extraProps()).containsEntry("iamHost", "my-cluster.cluster-XYZ.rds.amazonaws.com");
    }

    @Test
    void withIamIsIdempotentForPluginList() {
        WrapperPluginConfig c = WrapperPluginConfig.fromCsv("iam,efm2").withIam("us-west-2", null);
        assertThat(c.plugins()).containsExactly("iam", "efm2");
    }

    @Test
    void withIamRejectsBlankRegion() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> WrapperPluginConfig.empty().withIam("", null));
    }

    @Test
    void withIamRejectsNullRegion() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> WrapperPluginConfig.empty().withIam(null, "my-cluster"));
    }

    @Test
    void withIamRejectsBlankHostAsAbsent() {
        WrapperPluginConfig c = WrapperPluginConfig.empty().withIam("us-east-1", "   ");
        assertThat(c.extraProps()).doesNotContainKey("iamHost");
    }

    @Test
    void withIamPreservesPriorExtraProps() {
        WrapperPluginConfig c = WrapperPluginConfig.empty()
                .withProp("clusterTopologyRefreshRateMs", "30000")
                .withIam("us-west-2", null);
        assertThat(c.extraProps()).containsEntry("clusterTopologyRefreshRateMs", "30000");
        assertThat(c.extraProps()).containsEntry("iamRegion", "us-west-2");
    }

    @Test
    void withIamAppendsIamWhenAbsent() {
        WrapperPluginConfig c = WrapperPluginConfig.fromCsv("failover2,efm2").withIam("us-west-2", null);
        assertThat(c.plugins()).containsExactly("failover2", "efm2", "iam");
    }

    @Test
    void withIamDoesNotMutateOriginal() {
        WrapperPluginConfig base = WrapperPluginConfig.auroraDefaults();
        base.withIam("us-west-2", "h.example.com");
        assertThat(base.plugins()).doesNotContain("iam");
        assertThat(base.extraProps()).isEmpty();
    }
}
