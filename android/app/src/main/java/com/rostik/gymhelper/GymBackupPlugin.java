package com.rostik.gymhelper;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import com.google.android.gms.auth.GoogleAuthUtil;
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.Task;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

@CapacitorPlugin(name = "GymBackup")
public class GymBackupPlugin extends Plugin {

    private static final String REL_DIR = Environment.DIRECTORY_DOCUMENTS + "/GYMhelper/backups";
    private static final String DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata";
    private static final String TOKEN_SCOPES = "oauth2:https://www.googleapis.com/auth/drive.appdata openid profile email";

    @PluginMethod
    public void startGoogleAuth(PluginCall call) {
        GoogleSignInOptions gso = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestEmail()
                .requestProfile()
                .requestScopes(new Scope(DRIVE_APPDATA_SCOPE))
                .build();

        GoogleSignInClient client = GoogleSignIn.getClient(getContext(), gso);
        Intent signInIntent = client.getSignInIntent();
        startActivityForResult(call, signInIntent, "handleGoogleSignInResult");
    }

    @ActivityCallback
    private void handleGoogleSignInResult(PluginCall call, ActivityResult result) {
        if (call == null) return;

        int code = result.getResultCode();
        Intent data = result.getData();

        if (data == null) {
            call.reject("resultCode=" + code + ", data=null");
            return;
        }

        Task<GoogleSignInAccount> task = GoogleSignIn.getSignedInAccountFromIntent(data);
        try {
            GoogleSignInAccount account = task.getResult(com.google.android.gms.common.api.ApiException.class);
            if (account == null || account.getAccount() == null) {
                call.reject("resultCode=" + code + ", account=null");
                return;
            }
            new Thread(() -> {
                try {
                    String accessToken = GoogleAuthUtil.getToken(getContext(), account.getAccount(), TOKEN_SCOPES);
                    JSObject res = new JSObject();
                    res.put("accessToken", accessToken);
                    res.put("expiresIn", 3600);
                    call.resolve(res);
                } catch (Exception e) {
                    call.reject("tokenErr: " + e.getClass().getSimpleName() + ": " + e.getMessage(), e);
                }
            }).start();
        } catch (com.google.android.gms.common.api.ApiException e) {
            call.reject("resultCode=" + code + ", statusCode=" + e.getStatusCode() + ", msg=" + e.getMessage(), e);
        } catch (Exception e) {
            call.reject("resultCode=" + code + ", err=" + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void saveBackup(PluginCall call) {
        String fileName = call.getString("fileName");
        String json = call.getString("json");
        if (fileName == null || json == null) {
            call.reject("fileName and json are required");
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver resolver = getContext().getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, REL_DIR);

                Uri uri = resolver.insert(MediaStore.Files.getContentUri("external"), values);
                if (uri == null) {
                    call.reject("MediaStore insert failed");
                    return;
                }
                try (OutputStream os = resolver.openOutputStream(uri)) {
                    if (os == null) {
                        call.reject("openOutputStream failed");
                        return;
                    }
                    os.write(json.getBytes(StandardCharsets.UTF_8));
                }
                JSObject res = new JSObject();
                res.put("fileName", fileName);
                res.put("uri", uri.toString());
                call.resolve(res);
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "GYMhelper/backups");
                if (!dir.exists() && !dir.mkdirs()) {
                    call.reject("mkdirs failed");
                    return;
                }
                File out = new File(dir, fileName);
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(json.getBytes(StandardCharsets.UTF_8));
                }
                JSObject res = new JSObject();
                res.put("fileName", fileName);
                res.put("path", out.getAbsolutePath());
                call.resolve(res);
            }
        } catch (Exception e) {
            call.reject("saveBackup error: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void listBackups(PluginCall call) {
        JSArray arr = new JSArray();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver resolver = getContext().getContentResolver();
                Uri collection = MediaStore.Files.getContentUri("external");
                String[] projection = {
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED
                };
                String selection = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND " +
                    MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
                String[] selectionArgs = new String[]{"%GYMhelper/backups%", "gymhelper-backup-%.json"};
                String sortOrder = MediaStore.MediaColumns.DISPLAY_NAME + " DESC";

                List<JSObject> items = new ArrayList<>();
                try (Cursor c = resolver.query(collection, projection, selection, selectionArgs, sortOrder)) {
                    if (c != null) {
                        int idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
                        int nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
                        int sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);
                        int modCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED);
                        while (c.moveToNext()) {
                            long id = c.getLong(idCol);
                            String name = c.getString(nameCol);
                            Uri itemUri = Uri.withAppendedPath(collection, String.valueOf(id));
                            JSObject obj = new JSObject();
                            obj.put("id", itemUri.toString());
                            obj.put("uri", itemUri.toString());
                            obj.put("fileName", name);
                            obj.put("size", c.getLong(sizeCol));
                            obj.put("modifiedMs", c.getLong(modCol) * 1000L);
                            items.add(obj);
                        }
                    }
                }
                items.sort((a, b) -> b.getString("fileName", "").compareTo(a.getString("fileName", "")));
                for (JSObject o : items) arr.put(o);
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "GYMhelper/backups");
                File[] files = dir.listFiles((d, name) -> name.startsWith("gymhelper-backup-") && name.endsWith(".json"));
                if (files != null) {
                    Arrays.sort(files, Comparator.comparing(File::getName).reversed());
                    for (File f : files) {
                        JSObject obj = new JSObject();
                        obj.put("id", f.getAbsolutePath());
                        obj.put("path", f.getAbsolutePath());
                        obj.put("fileName", f.getName());
                        obj.put("size", f.length());
                        obj.put("modifiedMs", f.lastModified());
                        arr.put(obj);
                    }
                }
            }
            JSObject res = new JSObject();
            res.put("backups", arr);
            call.resolve(res);
        } catch (Exception e) {
            call.reject("listBackups error: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void readBackup(PluginCall call) {
        String uriStr = call.getString("uri");
        String path = call.getString("path");
        try {
            StringBuilder sb = new StringBuilder();
            if (uriStr != null && !uriStr.isEmpty()) {
                try (InputStream is = getContext().getContentResolver().openInputStream(Uri.parse(uriStr))) {
                    if (is == null) { call.reject("openInputStream failed"); return; }
                    readStream(is, sb);
                }
            } else if (path != null && !path.isEmpty()) {
                try (InputStream is = new FileInputStream(new File(path))) {
                    readStream(is, sb);
                }
            } else {
                call.reject("uri or path required");
                return;
            }
            JSObject res = new JSObject();
            res.put("json", sb.toString());
            call.resolve(res);
        } catch (Exception e) {
            call.reject("readBackup error: " + e.getMessage(), e);
        }
    }

    private void readStream(InputStream is, StringBuilder sb) throws Exception {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
    }
}
