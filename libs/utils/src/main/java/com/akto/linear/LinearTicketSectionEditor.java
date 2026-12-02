package com.akto.linear;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LinearTicketSectionEditor {

    private static final String HEADING_PREFIX = "## ";
    private static final Pattern FENCE = Pattern.compile("^\\s*(`{3,}|~{3,})");

    @Getter
    @AllArgsConstructor
    public static class Result {
        private final String description;
        private final List<String> added;
        private final List<String> replaced;
        private final List<String> removed;
        private final List<String> missing;

        public boolean isChanged() {
            return !added.isEmpty() || !replaced.isEmpty() || !removed.isEmpty();
        }
    }

    @AllArgsConstructor
    private static final class Block {
        private final String heading;
        private String text;
    }

    public static Result apply(String description, Map<String, String> sectionsToSet, List<String> sectionsToRemove) {
        List<Block> blocks = split(description == null ? "" : description);
        List<String> added = new ArrayList<>();
        List<String> replaced = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        if (sectionsToRemove != null) {
            for (String heading : sectionsToRemove) {
                Block block = find(blocks, heading);
                if (block == null) {
                    missing.add(heading);
                } else {
                    blocks.remove(block);
                    removed.add(block.heading);
                }
            }
        }

        if (sectionsToSet != null) {
            for (Map.Entry<String, String> entry : sectionsToSet.entrySet()) {
                String heading = entry.getKey().trim();
                String body = entry.getValue().trim();
                Block block = find(blocks, heading);
                if (block == null) {
                    Block last = blocks.get(blocks.size() - 1);
                    if (!last.text.isEmpty() && !last.text.endsWith("\n\n")) {
                        last.text = last.text.endsWith("\n") ? last.text + "\n" : last.text + "\n\n";
                    }
                    blocks.add(new Block(heading, sectionText(heading, body)));
                    added.add(heading);
                } else if (!block.text.trim().equals(sectionText(block.heading, body).trim())) {
                    block.text = sectionText(block.heading, body);
                    replaced.add(block.heading);
                }
            }
        }

        StringBuilder joined = new StringBuilder();
        for (Block block : blocks) {
            joined.append(block.text);
        }
        return new Result(joined.toString(), added, replaced, removed, missing);
    }

    private static String sectionText(String heading, String body) {
        return HEADING_PREFIX + heading + "\n\n" + body + "\n\n";
    }

    private static List<Block> split(String description) {
        List<Block> blocks = new ArrayList<>();
        Block current = new Block(null, "");
        blocks.add(current);
        String fence = null;
        StringBuilder text = new StringBuilder();
        for (String line : description.split("(?<=\n)", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            Matcher matcher = FENCE.matcher(line);
            if (fence == null && matcher.find()) {
                fence = matcher.group(1);
            } else if (fence != null && line.trim().startsWith(fence) && line.trim().replace(fence.substring(0, 1), "").isEmpty()) {
                fence = null;
            } else if (fence == null && line.startsWith(HEADING_PREFIX)) {
                current.text = text.toString();
                text = new StringBuilder();
                current = new Block(line.substring(HEADING_PREFIX.length()).trim(), "");
                blocks.add(current);
            }
            text.append(line);
        }
        current.text = text.toString();
        return blocks;
    }

    private static Block find(List<Block> blocks, String heading) {
        String wanted = normalize(heading);
        for (Block block : blocks) {
            if (block.heading != null && normalize(block.heading).equals(wanted)) {
                return block;
            }
        }
        return null;
    }

    private static String normalize(String heading) {
        return heading == null ? "" : heading.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
