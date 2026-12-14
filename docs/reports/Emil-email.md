**To:** [redacted]
**Subject:** HUR 9.0 doesn't start with AAWireless dongle on Android 5.1 — USB device-filter regression vs 7.2.3 (with fix)

---

Hi Emil,

First, thanks for Headunit Reloaded — it's the only thing that gives me wireless Android Auto in my car. I dug into a long-standing problem on my unit and found what looks like a clear regression between 7.2.3 and 9.0, with a one-line fix. Full detail and logs below; I'm happy to test anything.

### My setup
- **Car / head unit:** Geely Geometry C (2022). ECARX / MediaTek unit, **Android 5.1 (API 22)**, **not rooted**, SELinux disabled. Apps sideloaded.
- **Dongle:** AAWireless Two, firmware 11.3.0 (kept on latest). Plugged into the head unit's USB port.
- **HUR:** 7.2.3 works as a daily driver. I also tested **9.0** and (separately) Headunit Revived 4.0.0-beta1.

### Symptom
- With **7.2.3**, the dongle reliably starts a wireless AA session.
- With **9.0**, HUR never launches when I plug the dongle in — no takeover, nothing. A **wired phone**, by contrast, works fine on 9.0.
- So the problem is specific to the **dongle's idle (pre-AOA) state**, not AA itself.

### Root cause — USB device-filter regression
The dongle, before anything talks to it, enumerates under **Google's VID** in an idle mode. Captured live on my unit:

```
UsbDevice[ mVendorId=6353 (0x18D1)  mProductId=20193 (0x4EE1)
           mClass=0  mSubclass=0  mProtocol=0  mManufacturerName=AAWireless ]
```

Comparing `res/xml/usb_device_filter.xml` across versions (Google VID 6353 rules only):

**7.2.3 (works):**
```xml
<usb-device vendor-id="6353" />        <!-- bare rule: matches ANY 0x18D1 device, incl. idle 0x4EE1 -->
```

**9.0 (fails):**
```xml
<usb-device product-id="11520" vendor-id="6353" />   <!-- 0x2D00 = AOA accessory mode -->
<usb-device product-id="11521" vendor-id="6353" />   <!-- 0x2D01 = AOA + ADB -->
<usb-device class="255" vendor-id="6353" />
<usb-device class="6"   vendor-id="6353" />
<!-- the bare <usb-device vendor-id="6353" /> rule is gone -->
```

The dongle's idle descriptor is **product-id 20193, class 0** — it matches **neither** the product-id rules (11520/11521) **nor** the class rules (6/255). So on 9.0 the system never fires `USB_DEVICE_ATTACHED` for HUR, HUR never launches, and the AOA handshake that would flip the dongle into accessory mode never happens.

On 7.2.3 the bare rule catches the idle attach, HUR launches and runs the AOA `controlTransfer` handshake ("Android" / "Android Auto" / …), and the dongle then re-enumerates as **0x18D1:0x2D00 (11520)** — which every version matches. That's the whole difference.

**This also explains why a wired phone still works on 9.0:** a phone negotiates AOA and enumerates directly as 0x2D00, which the product-id rule matches. Only the dongle's idle 0x4EE1 state needs the bare rule.

### The fix (verified)
Re-add the bare rule to `res/xml/usb_device_filter.xml`:

```xml
<usb-device vendor-id="6353" />
```

I rebuilt 9.0 with just this change (re-added the bare rule, repacked, re-signed) and **the dongle is detected again** — HUR launches on the idle attach exactly as 7.2.3 does.

### One caveat on my specific unit
Even with detection fixed, patched 9.0 didn't hold a full session on my Android-5.1 unit — its transport service started and then tore down (`TransporterService.onDestroy`). That looks like a separate Android-5.1 / newer-stack issue rather than the filter problem, so I've stayed on 7.2.3 here. The **filter regression itself is unit-independent**, though — any car whose dongle sits at 0x18D1:0x4EE1 will fail to launch 9.0 until the bare rule is back. (Happy to pull more logs on the session teardown if useful.)

### Attachments
- `filter-diff-summary.txt` — the comparison above, condensed
- `usb_device_filter__HUR_7.2.3__WORKING.xml` / `__HUR_9.0__FAILS.xml` — the actual decoded filters
- `dongle-enumeration.txt` — the live idle→AOA trace (serial redacted)
- `patched-apps-on-android5.1.txt` — behavior after the fix

Thanks again, and let me know if you want anything else tested.

Best,
Pasha
