package de.inffin.finance;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * REQ-QA-007 / REQ-PRIV-001: Jede REQ-* aus der Spec muss in docs/testabdeckung.md
 * auf mindestens einen automatisierten Test gemappt sein; referenzierte Testmethoden muessen existieren.
 */
class SpecCoverageTest {

    private static Path root() {
        return Path.of("").toAbsolutePath().normalize();
    }

    @Test
    void everySpecRequirementIsMappedToAnExistingAutomatedTest() throws Exception {
        Path spec = root().resolve("docs/finanzuebersicht-spec-v1.md");
        Path mapping = root().resolve("docs/testabdeckung.md");
        assertTrue(Files.exists(spec), "Spec fehlt");
        assertTrue(Files.exists(mapping), "docs/testabdeckung.md fehlt (REQ-QA-007)");

        Set<String> reqs = extractReqIds(Files.readString(spec));
        assertFalse(reqs.isEmpty(), "Keine REQ-IDs in Spec gefunden");
        String mappingText = Files.readString(mapping);

        Set<String> testMethods = collectTestMethods();
        List<String> missing = new ArrayList<>();
        List<String> badRefs = new ArrayList<>();

        for (String req : reqs.stream().sorted().toList()) {
            Pattern linePattern = Pattern.compile("(?m)^\\|\\s*" + Pattern.quote(req) + "\\s*\\|\\s*([^|]+)\\|");
            Matcher m = linePattern.matcher(mappingText);
            if (!m.find()) {
                missing.add(req);
                continue;
            }
            String refs = m.group(1).trim();
            if (refs.isEmpty() || refs.equals("-")) {
                missing.add(req);
                continue;
            }
            for (String ref : refs.split("[,;]")) {
                String r = ref.trim();
                if (r.isEmpty()) continue;
                // allow class#method or class
                String methodName = r.contains("#") ? r.substring(r.indexOf('#') + 1).trim() : null;
                String className = r.contains("#") ? r.substring(0, r.indexOf('#')).trim() : r;
                if (className.isEmpty()) {
                    badRefs.add(req + " -> " + r);
                    continue;
                }
                boolean classExists = testMethods.stream().anyMatch(tm -> tm.startsWith(className + "#") || tm.equals(className));
                if (!classExists) {
                    badRefs.add(req + " -> Klasse nicht gefunden: " + className);
                    continue;
                }
                if (methodName != null && !methodName.isEmpty() && !testMethods.contains(className + "#" + methodName)) {
                    badRefs.add(req + " -> Methode nicht gefunden: " + className + "#" + methodName);
                }
            }
        }

        assertTrue(missing.isEmpty(), "REQ ohne Test-Mapping in docs/testabdeckung.md: " + missing);
        assertTrue(badRefs.isEmpty(), "Ungültige Test-Referenzen in docs/testabdeckung.md: " + badRefs);
    }

    static Set<String> extractReqIds(String text) {
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("REQ-[A-Z0-9]+-[0-9]{3}").matcher(text);
        while (m.find()) out.add(m.group());
        return out;
    }

    private static Set<String> collectTestMethods() throws Exception {
        Path testRoot = root().resolve("src/test/java");
        if (!Files.exists(testRoot)) return Set.of();
        Set<String> out = new TreeSet<>();
        Pattern classPat = Pattern.compile("\\bclass\\s+([A-Za-z0-9_]+)\\b");
        Pattern methodPat = Pattern.compile("\\bvoid\\s+([A-Za-z0-9_]+)\\s*\\(");
        try (Stream<Path> s = Files.walk(testRoot)) {
            for (Path p : s.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(p);
                Matcher cm = classPat.matcher(text);
                String className = cm.find() ? cm.group(1) : null;
                if (className == null) continue;
                out.add(className);
                Matcher mm = methodPat.matcher(text);
                while (mm.find()) out.add(className + "#" + mm.group(1));
            }
        }
        return out;
    }
}
