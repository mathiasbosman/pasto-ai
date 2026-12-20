package be.pasto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Visualization.Metric.class, name = "metric"),
    @JsonSubTypes.Type(value = Visualization.Gauge.class, name = "gauge"),
    @JsonSubTypes.Type(value = Visualization.Battery.class, name = "battery"),
    @JsonSubTypes.Type(value = Visualization.Line.class, name = "line"),
    @JsonSubTypes.Type(value = Visualization.EnergyFlow.class, name = "energyFlow")
})
sealed interface Visualization {
    record Metric(String title, double value, String unit) implements Visualization {}
    record Gauge(String title, double value, double min, double max, String unit) implements Visualization {}
    record Battery(String title, double value) implements Visualization {}
    record Line(String title, List<Double> values, String unit) implements Visualization {}
    record EnergyFlow(String title, List<Flow> flows, String unit) implements Visualization {}
    record Flow(String from, String to, double value) {}
}
