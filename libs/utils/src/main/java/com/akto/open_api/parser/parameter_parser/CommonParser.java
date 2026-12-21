package com.akto.open_api.parser.parameter_parser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.akto.open_api.parser.ContentParser;

import io.swagger.oas.inflector.examples.ExampleBuilder;
import io.swagger.oas.inflector.examples.models.Example;
import io.swagger.oas.inflector.examples.models.NullExample;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;

public class CommonParser {

    /**
     * Parameters given as a $ref to components/parameters, resolved. OpenAPI 3.1 lets a $ref carry fields beside it
     * (name, in, schema, ...); the parser leaves such a parameter unresolved, with only those fields, often without
     * `in`. The referenced parameter is used and the fields beside the reference win.
     */
    public static List<Parameter> resolveRefs(List<Parameter> parameters, Map<String, Parameter> shared) {
        if (parameters == null) return null;
        List<Parameter> out = new ArrayList<>();
        for (Parameter parameter : parameters) {
            out.add(resolveRef(parameter, shared, 0));
        }
        return out;
    }

    private static Parameter resolveRef(Parameter parameter, Map<String, Parameter> shared, int depth) {
        if (parameter == null || parameter.get$ref() == null || shared == null || depth > 5) return parameter;
        String ref = parameter.get$ref();
        Parameter target = shared.get(ref.substring(ref.lastIndexOf('/') + 1));
        if (target == null) return parameter;
        target = resolveRef(target, shared, depth + 1);
        Parameter merged = new Parameter()
                .name(parameter.getName() != null ? parameter.getName() : target.getName())
                .in(parameter.getIn() != null ? parameter.getIn() : target.getIn())
                .description(parameter.getDescription() != null ? parameter.getDescription() : target.getDescription())
                .required(parameter.getRequired() != null ? parameter.getRequired() : target.getRequired())
                .schema(parameter.getSchema() != null ? parameter.getSchema() : target.getSchema())
                .example(parameter.getExample() != null ? parameter.getExample() : target.getExample())
                .examples(parameter.getExamples() != null ? parameter.getExamples() : target.getExamples())
                .style(parameter.getStyle() != null ? parameter.getStyle() : target.getStyle())
                .explode(parameter.getExplode() != null ? parameter.getExplode() : target.getExplode())
                .content(parameter.getContent() != null ? parameter.getContent() : target.getContent());
        return merged;
    }

    /**
     * A value for a header, query or response-header schema. The example builder gives nothing for OpenAPI 3.1
     * schemas and a NullExample for a property whose example is null; both fall back to a generated value.
     */
    public static String schemaExample(Schema<?> schema) {
        if (schema == null) return "";
        Example example = null;
        try {
            example = ExampleBuilder.fromSchema(schema, null);
        } catch (Exception e) {
            example = null;
        }
        if (example != null && !(example instanceof NullExample)) {
            String value = example.asString();
            if (value != null && !"null".equals(value)) return value;
        }
        Object generated = ContentParser.exampleValue(schema);
        return generated == null || generated instanceof java.util.Map || generated instanceof List ? "" : String.valueOf(generated);
    }

    /** The parameter's location, null-safe: `in` is missing on a parameter the parser could not resolve. */
    public static boolean isIn(Parameter parameter, String location) {
        return parameter != null && location.equalsIgnoreCase(parameter.getIn());
    }

    public static String getExistingExample(Parameter parameter) {
        String ret = present(parameter.getExample());
        if (ret == null && parameter.getExamples() != null) {
            for (String exampleName : parameter.getExamples().keySet()) {
                ret = parameter.getExamples().get(exampleName) == null ? null
                        : present(parameter.getExamples().get(exampleName).getValue());
                break;
            }
        }
        if (ret == null && parameter.getSchema() != null) {
            ret = present(parameter.getSchema().getExample());
        }
        return ret;
    }

    /** An example as text; a JSON null (how 3.1 specs often write "no example") counts as none. */
    private static String present(Object example) {
        if (example == null) return null;
        if (example instanceof com.fasterxml.jackson.databind.JsonNode && ((com.fasterxml.jackson.databind.JsonNode) example).isNull()) {
            return null;
        }
        if (example instanceof com.fasterxml.jackson.databind.JsonNode && ((com.fasterxml.jackson.databind.JsonNode) example).isTextual()) {
            return ((com.fasterxml.jackson.databind.JsonNode) example).asText();
        }
        return example.toString();
    }
}