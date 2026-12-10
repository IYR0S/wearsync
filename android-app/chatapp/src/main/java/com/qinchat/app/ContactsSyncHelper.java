package com.qinchat.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.provider.ContactsContract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Syncs contacts from Android's built-in ContactsContract (Phonebook) into QinChat (WhatsApp FSK).
 * Normalizes Israeli numbers (+972 / 05X-XXXXXXX -> 05XXXXXXXX), deduplicates by phone,
 * and auto-resolves real contact names for existing chats.
 */
public final class ContactsSyncHelper {

    public static final class DeviceContact {
        public final String phone;
        public final String name;

        public DeviceContact(String phone, String name) {
            this.phone = phone;
            this.name = name;
        }
    }

    private ContactsSyncHelper() {
    }

    public static List<DeviceContact> loadDeviceContacts(Context context) {
        Map<String, String> byPhone = new LinkedHashMap<String, String>();
        if (context == null) {
            return new ArrayList<DeviceContact>();
        }
        ContentResolver cr = context.getContentResolver();
        Cursor c = null;
        try {
            c = cr.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    null,
                    null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
            if (c != null) {
                while (c.moveToNext()) {
                    String name = c.getString(0);
                    String rawNum = c.getString(1);
                    String norm = VoicemailCalc.normalizePhone(rawNum);
                    if (norm.length() < 9 || norm.length() > 12) {
                        continue;
                    }
                    String cleanName = (name == null || name.trim().isEmpty())
                            ? VoicemailCalc.formatDisplayPhone(norm)
                            : name.trim();
                    if (!byPhone.containsKey(norm)) {
                        byPhone.put(norm, cleanName);
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }

        List<DeviceContact> list = new ArrayList<DeviceContact>(byPhone.size());
        for (Map.Entry<String, String> e : byPhone.entrySet()) {
            list.add(new DeviceContact(e.getKey(), e.getValue()));
        }
        Collections.sort(list, new Comparator<DeviceContact>() {
            @Override
            public int compare(DeviceContact a, DeviceContact b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return list;
    }

    /**
     * Resolves real names from the phonebook for any chats currently stored in ChatDatabase,
     * and optionally imports all device contacts if the user requested a full sync.
     */
    public static int syncNamesIntoDatabase(Context context, ChatDatabase db, boolean importAll) {
        List<DeviceContact> deviceList = loadDeviceContacts(context);
        if (deviceList.isEmpty() || db == null) {
            return 0;
        }
        Map<String, String> phoneToName = new LinkedHashMap<String, String>();
        for (DeviceContact dc : deviceList) {
            phoneToName.put(dc.phone, dc.name);
        }

        int updated = 0;
        if (importAll) {
            String myPhone = new ChatPrefs(context).getMyPhone();
            for (DeviceContact dc : deviceList) {
                if (dc.phone.equals(myPhone)) continue;
                db.upsertContact(dc.phone, dc.name);
                updated++;
            }
        } else {
            List<ChatDatabase.ContactRow> existing = db.getContacts();
            for (ChatDatabase.ContactRow row : existing) {
                String realName = phoneToName.get(row.phone);
                if (realName != null && !realName.equals(row.name)) {
                    db.upsertContact(row.phone, realName);
                    updated++;
                }
            }
        }
        return updated;
    }
}
