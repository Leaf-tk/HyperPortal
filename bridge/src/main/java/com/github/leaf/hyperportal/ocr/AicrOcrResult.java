// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ocr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** AICR V2 text, line/character coordinates, and NER entities. */
public final class AicrOcrResult {
    public final String text;
    public final List<Line> lines;
    public final List<Entity> entities;
    public final int imageWidth;
    public final int imageHeight;

    public AicrOcrResult(String text, List<Line> lines) {
        this(text, lines, Collections.emptyList(), 0, 0);
    }

    public AicrOcrResult(String text, List<Line> lines, List<Entity> entities) {
        this(text, lines, entities, 0, 0);
    }

    public AicrOcrResult(String text, List<Line> lines, List<Entity> entities,
                         int imageWidth, int imageHeight) {
        this.text = text;
        this.lines = lines == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(lines));
        this.entities = entities == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(entities));
        this.imageWidth = imageWidth;
        this.imageHeight = imageHeight;
    }

    public static final class Line {
        public final String text;
        public final float[] polygon;
        public final float[] box;
        public final int lineId;
        public final int paragraphIndex;
        public final float confidence;
        public final List<CharBox> chars;

        public Line(String text, float[] polygon, float[] box) {
            this(text, polygon, box, -1, 0, 1.0f, Collections.emptyList());
        }

        public Line(String text, float[] polygon, float[] box,
                    int lineId, int paragraphIndex, float confidence, List<CharBox> chars) {
            this.text = text;
            this.polygon = polygon;
            this.box = box;
            this.lineId = lineId;
            this.paragraphIndex = paragraphIndex;
            this.confidence = confidence;
            this.chars = chars == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(chars));
        }
    }

    public static final class CharBox {
        public final String text;
        public final float[] polygon;
        public final float[] box;
        public final float confidence;

        public CharBox(String text, float[] polygon, float[] box, float confidence) {
            this.text = text;
            this.polygon = polygon;
            this.box = box;
            this.confidence = confidence;
        }
    }

    public static final class Entity {
        public final String text;
        public final int type;
        public final int lineId;
        public final int start;
        public final int end;
        public final float[] polygon;
        public final float[] box;

        public Entity(String text, int type, int lineId, int start, int end,
                      float[] polygon, float[] box) {
            this.text = text;
            this.type = type;
            this.lineId = lineId;
            this.start = start;
            this.end = end;
            this.polygon = polygon;
            this.box = box;
        }
    }
}
