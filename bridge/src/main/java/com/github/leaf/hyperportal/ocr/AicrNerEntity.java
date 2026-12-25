// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ocr;

/**
 * Pure-Java representation of {@code com.xiaomi.aicr.nlp.Entity} returned by
 * {@code com.xiaomi.aicr.plugin.INerService#extractForScreenRecognition(String)}.
 */
public final class AicrNerEntity {
    public static final int TYPE_LOC = 1;
    public static final int TYPE_ID = 2;
    public static final int TYPE_TEL = 3;
    public static final int TYPE_BCN = 4;
    public static final int TYPE_TRAIN = 5;
    public static final int TYPE_FLN = 6;
    public static final int TYPE_CAR = 7;
    public static final int TYPE_ORDER = 8;
    public static final int TYPE_ENO = 9;
    public static final int TYPE_MAIL = 10;
    public static final int TYPE_URL = 11;
    public static final int TYPE_RECEIPT = 12;
    public static final int TYPE_SCHEDULER = 13;
    public static final int TYPE_QUESTION = 14;
    public static final int TYPE_TRANSLATE = 15;
    public static final int TYPE_DATE = 103;

    public final String text;
    public final int type;
    public final int start;
    public final int end;

    public AicrNerEntity(String text, int type, int start, int end) {
        this.text = text == null ? "" : text;
        this.type = type;
        this.start = start;
        this.end = end;
    }

    public static String typeName(int type) {
        switch (type) {
            case TYPE_LOC: return "LOC";
            case TYPE_ID: return "ID";
            case TYPE_TEL: return "TEL";
            case TYPE_BCN: return "BCN";
            case TYPE_TRAIN: return "TRAIN";
            case TYPE_FLN: return "FLN";
            case TYPE_CAR: return "CAR";
            case TYPE_ORDER: return "ORDER";
            case TYPE_ENO: return "ENO";
            case TYPE_MAIL: return "MAIL";
            case TYPE_URL: return "URL";
            case TYPE_RECEIPT: return "RECEIPT";
            case TYPE_SCHEDULER: return "SCHEDULER";
            case TYPE_QUESTION: return "QUESTION";
            case TYPE_TRANSLATE: return "TRANSLATE";
            case TYPE_DATE: return "DATE";
            default: return "TYPE_" + type;
        }
    }

    @Override
    public String toString() {
        return typeName(type) + "(" + start + "," + end + "):" + text;
    }
}
