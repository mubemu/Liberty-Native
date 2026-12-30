package com.libertyrecomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One-time SAF access only. Imported resources remain private to the application. */
final class LsfgImport {
    private static final int PICK = 0x4c51, FOLDER = 0x4c52;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private TextView status;
    private Button choose, folder, remove;
    private int generation;
    private boolean available;
    boolean available(){return available;}

    private Runnable refresh=()->{};
    void attach(Activity activity, LinearLayout parent,Runnable onChange) {
        refresh=onChange;
        status = new TextView(activity);
        status.setTextColor(0xffbed1c6);
        status.setTextSize(15);
        parent.addView(status);
        TextView note=new TextView(activity);
        note.setText("Choose your compatible Lossless.dll. Only its shader data is read. The original file stays in place.");
        note.setTextColor(0xffbdc1c8);note.setTextSize(13);parent.addView(note);
        choose = button(activity, parent, "Import Lossless.dll");
        folder = button(activity, parent, "Find Lossless.dll in a folder");
        remove = button(activity, parent, "Remove imported DLL");
        choose.setOnClickListener(v -> pick(activity, PICK));
        folder.setOnClickListener(v -> pick(activity, FOLDER));
        remove.setOnClickListener(v -> new AlertDialog.Builder(activity)
                .setTitle("Remove imported DLL?")
                .setMessage("This deletes the app's private copy. Your original file stays in place.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove", (dialog, which) -> run(activity, 0, null, true))
                .show());
        run(activity, 0, null, false);
    }

    private static Button button(Activity a, LinearLayout p, String name) {
        Button b = new Button(a);
        b.setText(name);
        b.setAllCaps(false);
        MenuPatina.quickButton(b);
        p.addView(b);
        return b;
    }

    private void pick(Activity a, int request) {
        Intent intent = new Intent(request == PICK
                ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT_TREE);
        if (request == PICK) intent.addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { a.startActivityForResult(intent, request); }
        catch (android.content.ActivityNotFoundException | SecurityException e) {
            android.widget.Toast.makeText(a, "No document picker available.",
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    boolean onActivityResult(Activity a, int request, int result, Intent data) {
        if (request != PICK && request != FOLDER) return false;
        if (result == Activity.RESULT_OK && data != null && data.getData() != null)
            run(a, request, data.getData(), false);
        return true;
    }

    // Only the chosen directory itself. Never follow aliases or walk the device.
    private static Uri locate(ContentResolver resolver, Uri tree) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
        String[] fields = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE};
        Uri found = null;
        try (Cursor rows = resolver.query(children, fields, null, null, null)) {
            if (rows == null) throw new IOException("Folder unavailable.");
            int count = 0;
            while (rows.moveToNext()) {
                if (++count > 4096) throw new IOException("Folder too large.");
                if (!"Lossless.dll".equalsIgnoreCase(rows.getString(1))
                        || Document.MIME_TYPE_DIR.equals(rows.getString(2))) continue;
                if (found != null) throw new IOException("Multiple candidates.");
                found = DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0));
            }
        }
        if (found == null) throw new IOException("No match.");
        return found;
    }

    private void run(Activity activity, int request, Uri uri, boolean delete) {
        int current = ++generation;
        if (status != null) {
            status.setText("Checking private copy…");
            choose.setEnabled(false);
            folder.setEnabled(false);
            remove.setEnabled(false);
        }
        ContentResolver resolver = activity.getApplicationContext().getContentResolver();
        LsfgStore store = new LsfgStore(activity.getNoBackupFilesDir().toPath());
        IO.execute(() -> {
            String message = "";
            boolean installed = false;
            try {
                if (delete) store.remove();
                if (uri != null) {
                    if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
                        throw new IOException("Invalid document URI.");
                    Uri candidate = request == FOLDER ? locate(resolver, uri) : uri;
                    try (InputStream in = resolver.openInputStream(candidate)) {
                        store.install(in);
                        installed = true;
                    }
                }
            } catch (LsfgStore.Invalid e) {
                message = e.getMessage() + "\n";
            } catch (IOException | RuntimeException e) {
                message = delete ? "Could not remove the private copy.\n"
                        : "Could not import. Choose the original Lossless.dll directly (up to 16 MiB).\n";
            }
            boolean valid=false;
            boolean present = store.exists();
            if (!present) message += "No DLL imported.";
            else {
                try {
                    if (!installed) store.verify();
                    valid=true;
                    message += "Recognized LSFG shader set · 98 compute modules.";
                } catch (IOException | RuntimeException e) {
                    message += "Private copy failed verification. Replace or remove it.";
                }
            }
            final boolean available=valid;
            final String info=message;
            activity.runOnUiThread(() -> {
                if (current != generation || status == null
                        || activity.isFinishing() || activity.isDestroyed()) return;
                this.available=available;
                status.setText(info);
                choose.setText(present ? "Replace Lossless.dll" : "Import Lossless.dll");
                choose.setEnabled(true);
                folder.setEnabled(true);
                remove.setEnabled(present);
                remove.setVisibility(present ? android.view.View.VISIBLE : android.view.View.GONE);
                refresh.run();
            });
        });
    }
}
