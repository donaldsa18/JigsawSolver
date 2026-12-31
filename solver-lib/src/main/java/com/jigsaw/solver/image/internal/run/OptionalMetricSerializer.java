package com.jigsaw.solver.image.internal.run;

import java.io.IOException;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;

public final class OptionalMetricSerializer extends JsonSerializer<Double> {
    @Override
    public void serialize(Double value, JsonGenerator generator, SerializerProvider serializers) throws IOException {
        if (Double.isNaN(value)) {
            generator.writeNull();
        } else if (Double.isFinite(value)) {
            generator.writeNumber(value);
        } else {
            throw new IOException("Cannot serialize an infinite matching metric.");
        }
    }
}
