package com.clementcombier.iconnector;

import java.io.ByteArrayInputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** Reads iPathway version 1 XML and validates its structural references. */
public class PathwayXmlReader {

    public static final int MAX_XML_BYTES = 2_000_000;

    private static final Pattern ID =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_-]*");

    private static final Set<String> BLOCKS = Set.of(
            "activity",
            "output",
            "outcome",
            "impact"
    );

    private static final Set<String> KINDS = Set.of(
            "activity",
            "output",
            "outcome",
            "impact",
            "indicator",
            "datasource",
            "link",
            "accountability_ceiling"
    );

    public record Attribute(String name, String value) {}

    public record Declaration(
            String kind,
            String id,
            String label,
            String owner,
            String from,
            String to,
            List<Attribute> attributes
    ) {
        public Declaration {
            attributes = List.copyOf(attributes);
        }
    }

    public record Observation(String block, String datasource) {}

    public record Model(
            List<Declaration> declarations,
            List<Observation> observations
    ) {
        public Model {
            declarations = List.copyOf(declarations);
            observations = List.copyOf(observations);
        }
    }

    /** Parses a bounded document without resolving external entities. */
    public Model read(byte[] bytes) {
        if (bytes == null
                || bytes.length == 0
                || bytes.length > MAX_XML_BYTES) {
            throw invalid(
                    "Supply a nonempty XML document no larger than 2 MB."
            );
        }

        var factory = XMLInputFactory.newFactory();

        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(
                XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,
                false
        );
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");

        factory.setXMLResolver((publicId, systemId, base, namespace) -> {
            throw new XMLStreamException(
                    "External XML references are disabled."
            );
        });

        try {
            var xml = factory.createXMLStreamReader(
                    new ByteArrayInputStream(bytes)
            );

            try {
                xml.nextTag();
                expect(xml, "pathway");

                if (!"1".equals(required(xml, "version"))) {
                    throw invalid(
                            "Only iPathway XML version 1 is supported."
                    );
                }

                var declarations = new ArrayList<Declaration>();
                var observations = new ArrayList<Observation>();

                while (xml.nextTag()
                        == XMLStreamConstants.START_ELEMENT) {

                    if (declarations.size() + observations.size()
                            >= 10_000) {
                        throw invalid(
                                "Maximum 10,000 declarations and observations."
                        );
                    }

                    String kind = xml.getLocalName();
                    expect(xml, kind);

                    if (kind.equals("observe")) {
                        observations.add(new Observation(
                                required(xml, "block"),
                                required(xml, "datasource")
                        ));

                        if (xml.nextTag()
                                != XMLStreamConstants.END_ELEMENT) {
                            throw invalid("observe must be empty.");
                        }
                    } else {
                        if (!KINDS.contains(kind)) {
                            throw invalid(
                                    "Unsupported declaration: " + kind
                            );
                        }

                        declarations.add(readDeclaration(xml, kind));
                    }
                }

                // Consume the remainder so a second root cannot be ignored.
                while (xml.hasNext()) {
                    int event = xml.next();

                    if (event == XMLStreamConstants.START_ELEMENT
                            || event == XMLStreamConstants.DTD
                            || (event == XMLStreamConstants.CHARACTERS
                            && !xml.isWhiteSpace())) {
                        throw invalid(
                                "Unexpected content after pathway."
                        );
                    }
                }

                var model = new Model(declarations, observations);

                validate(model);

                return model;
            } finally {
                xml.close();
            }
        } catch (XMLStreamException failure) {
            throw invalid(
                    "Malformed XML; DTDs, entities and nested property "
                            + "markup are not accepted."
            );
        }
    }

    private Declaration readDeclaration(
            XMLStreamReader xml,
            String kind
    ) throws XMLStreamException {

        String id = required(xml, "id");
        String label = optional(xml, "label");
        String owner = optional(xml, "owner");
        String from = optional(xml, "from");
        String to = optional(xml, "to");

        var attributes = new ArrayList<Attribute>();

        while (xml.nextTag() == XMLStreamConstants.START_ELEMENT) {
            expect(xml, "attribute");

            if (attributes.size() >= 1_000) {
                throw invalid(
                        "Maximum 1,000 attributes per declaration."
                );
            }

            String name = required(xml, "name");
            String value = xml.getElementText();

            attributes.add(new Attribute(name, value));
        }

        return new Declaration(
                kind,
                id,
                label.isBlank() ? id : label,
                owner,
                from,
                to,
                attributes
        );
    }

    /** Resolves forward references after every declaration has been indexed. */
    private void validate(Model model) {
        var index = new LinkedHashMap<String, Declaration>();

        for (Declaration item : model.declarations()) {
            if (index.putIfAbsent(item.id(), item) != null) {
                throw invalid(
                        "Duplicate identifier: " + item.id()
                );
            }

            if (BLOCKS.contains(item.kind())
                    || Set.of("indicator", "datasource")
                    .contains(item.kind())) {

                if (!ID.matcher(item.id()).matches()) {
                    throw invalid(
                            "Invalid identifier: " + item.id()
                    );
                }
            }

            if (item.kind().equals("accountability_ceiling")
                    && !item.id().equals("@ceiling")) {
                throw invalid(
                        "The accountability ceiling identifier "
                                + "must be @ceiling."
                );
            }
        }

        var outgoing = new LinkedHashMap<String, List<String>>();
        var indegree = new LinkedHashMap<String, Integer>();

        for (Declaration item : model.declarations()) {
            if (BLOCKS.contains(item.kind())) {
                outgoing.put(item.id(), new ArrayList<>());
                indegree.put(item.id(), 0);
            }
        }

        if (outgoing.isEmpty()) {
            throw invalid(
                    "At least one pathway block is required."
            );
        }

        var links = new HashSet<List<String>>();

        for (Declaration item : model.declarations()) {
            if (item.kind().equals("indicator")) {
                reference(index, item.owner(), BLOCKS);

                for (Attribute attribute : item.attributes()) {
                    if (attribute.name().equals("source")) {
                        reference(
                                index,
                                attribute.value(),
                                Set.of("datasource")
                        );
                    }
                }
            }

            if (item.kind().equals("link")) {
                reference(index, item.from(), BLOCKS);
                reference(index, item.to(), BLOCKS);

                if (!links.add(List.of(item.from(), item.to()))) {
                    throw invalid(
                            "Duplicate contribution link: "
                                    + item.from() + " -> " + item.to()
                    );
                }

                outgoing.get(item.from()).add(item.to());
                indegree.merge(item.to(), 1, Integer::sum);
            }

            if (item.kind().equals("accountability_ceiling")) {
                for (Attribute attribute : item.attributes()) {
                    if (attribute.name().equals("through")) {
                        reference(
                                index,
                                attribute.value(),
                                BLOCKS
                        );
                    }
                }
            }
        }

        for (Observation observation : model.observations()) {
            reference(
                    index,
                    observation.block(),
                    Set.of("output", "outcome", "impact")
            );

            reference(
                    index,
                    observation.datasource(),
                    Set.of("datasource")
            );
        }

        var ready = new ArrayDeque<String>();

        indegree.forEach((id, count) -> {
            if (count == 0) {
                ready.add(id);
            }
        });

        int visited = 0;

        while (!ready.isEmpty()) {
            String id = ready.removeFirst();
            visited++;

            for (String target : outgoing.get(id)) {
                if (indegree.merge(target, -1, Integer::sum) == 0) {
                    ready.addLast(target);
                }
            }
        }

        if (visited != outgoing.size()) {
            throw invalid(
                    "Contribution links contain a cycle."
            );
        }
    }

    private static void reference(
            Map<String, Declaration> index,
            String id,
            Set<String> kinds
    ) {
        Declaration target = index.get(id);

        if (target == null || !kinds.contains(target.kind())) {
            throw invalid(
                    "Unresolved reference or invalid target type: " + id
            );
        }
    }

    private static void expect(
            XMLStreamReader xml,
            String name
    ) {
        String namespace = xml.getNamespaceURI();

        if (!xml.isStartElement()
                || !xml.getLocalName().equals(name)
                || (namespace != null && !namespace.isEmpty())) {
            throw invalid(
                    "Expected an unnamespaced " + name + " element."
            );
        }
    }

    private static String required(
            XMLStreamReader xml,
            String name
    ) {
        String value = optional(xml, name);

        if (value.isBlank()) {
            throw invalid(
                    "Missing " + name + " on " + xml.getLocalName()
            );
        }

        return value;
    }

    private static String optional(
            XMLStreamReader xml,
            String name
    ) {
        String value = xml.getAttributeValue(null, name);

        return value == null ? "" : value;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}