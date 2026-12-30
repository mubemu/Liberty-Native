package com.libertyrecomp;

import android.content.Context;
import android.os.Environment;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

final class ThorStorage {
    static File primary(Context context) {
        File external = context.getExternalFilesDir(null);
        return external == null ? context.getFilesDir() : external;
    }

    static List<File> mounted(Context context) {
        List<File> roots = new ArrayList<>();
        roots.add(primary(context));
        for (File root : context.getExternalFilesDirs(null)) {
            if (root != null && !roots.contains(root) && Environment.isExternalStorageRemovable(root)
                    && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(root))
                    && root.canWrite()) roots.add(root);
        }
        return roots;
    }

    static File selected(Context context) {
        return new File(context.getSharedPreferences("thor", Context.MODE_PRIVATE)
                .getString("volume", primary(context).getAbsolutePath()));
    }
}
