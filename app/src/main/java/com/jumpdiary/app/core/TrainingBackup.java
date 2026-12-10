package com.jumpdiary.app.core;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** A versioned UTF-8 CSV backup. The format has only enums, numbers, and canonical UUIDs. */
public final class TrainingBackup {
    private static final String FORMAT = "JumpDiaryBackup,1";
    private static final String COLUMNS =
            "id,date,mode,seconds,goal,finish,durationMs,cameraCount,draftCount,confirmedCount,trackingInterruptions";
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_RECORDS = 100_000;

    public static void write(OutputStream output, List<TrainingRecord> entries) throws IOException {
        if (entries.size() > MAX_RECORDS) {
            throw new IOException("记录数量超过单文件备份上限。");
        }
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        writer.write(FORMAT);
        writer.newLine();
        writer.write(COLUMNS);
        writer.newLine();
        for (TrainingRecord entry : entries) {
            writer.write(String.join(",", entry.id(), Long.toString(entry.date()), entry.plan().mode().name(),
                    Integer.toString(entry.plan().seconds()), Integer.toString(entry.plan().goal()),
                    entry.finish().name(), Long.toString(entry.durationMs()), Integer.toString(entry.cameraCount()),
                    Integer.toString(entry.draftCount()), Integer.toString(entry.confirmedCount()),
                    Integer.toString(entry.trackingInterruptions())));
            writer.newLine();
        }
        writer.flush();
    }

    public static List<TrainingRecord> read(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int size; (size = input.read(chunk)) != -1; ) {
            if (bytes.size() + size > MAX_BYTES) {
                throw new IOException("备份文件超过 16 MB。");
            }
            bytes.write(chunk, 0, size);
        }
        String content = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        if (content.startsWith("\ufeff")) {
            content = content.substring(1);
        }
        List<TrainingRecord> result = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(content))) {
            if (!FORMAT.equals(reader.readLine()) || !COLUMNS.equals(reader.readLine())) {
                throw new IOException("请选择跳绳日记导出的备份文件。");
            }
            int lineNumber = 2;
            for (String line; (line = reader.readLine()) != null; ) {
                lineNumber++;
                if (line.isEmpty()) {
                    continue;
                }
                if (result.size() >= MAX_RECORDS) {
                    throw new IOException("备份中的记录数量超过上限。");
                }
                try {
                    result.add(parse(line));
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("备份第 " + lineNumber + " 行的数据无效。", invalid);
                }
            }
        }
        return result;
    }

    private static TrainingRecord parse(String line) {
        if (line.length() > 180) {
            throw new IllegalArgumentException("记录行过长");
        }
        String[] value = line.split(",", -1);
        if (value.length != 11) {
            throw new IllegalArgumentException("列数不匹配");
        }
        return new TrainingRecord(value[0], Long.parseLong(value[1]),
                new Training.Plan(Training.Mode.valueOf(value[2]), Integer.parseInt(value[3]),
                        Integer.parseInt(value[4])),
                Training.Finish.valueOf(value[5]), Long.parseLong(value[6]), Integer.parseInt(value[7]),
                Integer.parseInt(value[8]), Integer.parseInt(value[9]), Integer.parseInt(value[10]));
    }

    private TrainingBackup() {}
}
