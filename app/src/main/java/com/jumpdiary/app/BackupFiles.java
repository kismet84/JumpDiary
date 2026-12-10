package com.jumpdiary.app;

import android.content.Context;
import android.net.Uri;

import com.jumpdiary.app.core.TrainingBackup;
import com.jumpdiary.app.core.TrainingRecord;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/** Uses caller-selected documents; the training database is only touched after input validation. */
final class BackupFiles {
    record Restore(int added, int skipped) {}

    static int exportFile(Context context, Uri document) throws IOException {
        try (TrainingStore store = new TrainingStore(context);
             OutputStream output = context.getContentResolver().openOutputStream(document, "wt")) {
            if (output == null) {
                throw new IOException("无法打开备份文件进行写入。");
            }
            List<TrainingRecord> records = store.list();
            TrainingBackup.write(output, records);
            return records.size();
        }
    }

    static Restore restoreFile(Context context, Uri document) throws IOException {
        List<TrainingRecord> records;
        try (InputStream input = context.getContentResolver().openInputStream(document)) {
            if (input == null) {
                throw new IOException("无法读取备份文件。");
            }
            records = TrainingBackup.read(input);
        }
        try (TrainingStore store = new TrainingStore(context)) {
            int added = store.restore(records);
            return new Restore(added, records.size() - added);
        }
    }

    private BackupFiles() {}
}
