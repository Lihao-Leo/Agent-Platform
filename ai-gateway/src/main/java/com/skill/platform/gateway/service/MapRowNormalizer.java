package com.skill.platform.gateway.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * selectMaps 行键归一化（V3.1）：
 * H2 对未加引号的列别名统一返回大写（COSTPOINTS / SKILL_CODE），MySQL 返回书写原样
 * （costPoints / skill_code）——直接透传给前端（或服务端 get）会因键不匹配而空白/NPE。
 * 本工具按「忽略大小写与下划线」匹配源键，重建为调用方声明的规范键集合。
 */
public final class MapRowNormalizer {

    private MapRowNormalizer() {
    }

    /** 规范化一行：只保留 targets 声明的键（值取自大小写/下划线不敏感的匹配源） */
    public static Map<String, Object> normalize(Map<String, Object> row, String... targets) {
        Map<String, Object> out = new HashMap<>();
        for (String target : targets) {
            Object value = find(row, target);
            if (value != null) {
                out.put(target, value);
            }
        }
        return out;
    }

    public static List<Map<String, Object>> normalizeAll(List<Map<String, Object>> rows,
                                                         String... targets) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            out.add(normalize(row, targets));
        }
        return out;
    }

    /** 忽略大小写与下划线的键查找 */
    public static Object find(Map<String, Object> row, String key) {
        Object direct = row.get(key);
        if (direct != null) {
            return direct;
        }
        String wanted = squash(key);
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (squash(entry.getKey()).equals(wanted)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String squash(String key) {
        StringBuilder sb = new StringBuilder(key.length());
        for (char c : key.toCharArray()) {
            if (c != '_') {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }
}
