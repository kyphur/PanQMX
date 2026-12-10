package org.ham.qmxpan;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** The QMX's USB serial (CDC-ACM) CAT port, driven directly through Android's USB host API. */
final class CatPort {
    private final UsbDeviceConnection conn;
    private final UsbInterface ctrl, data;
    private final UsbEndpoint in, out;
    private final byte[] buf = new byte[512];

    private CatPort(UsbDeviceConnection conn, UsbInterface ctrl, UsbInterface data,
                    UsbEndpoint in, UsbEndpoint out) {
        this.conn = conn;
        this.ctrl = ctrl;
        this.data = data;
        this.in = in;
        this.out = out;
    }

    static boolean hasCdc(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            if (d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA) return true;
        }
        return false;
    }

    static CatPort open(UsbManager usb, UsbDevice d) throws IOException {
        UsbInterface data = null, ctrl = null;
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA && f.getAlternateSetting() == 0) {
                data = f;
                break;
            }
        }
        if (data == null) throw new IOException("no serial port");
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getId() == data.getId() - 1 && f.getInterfaceClass() == UsbConstants.USB_CLASS_COMM) ctrl = f;
        }
        UsbEndpoint in = null, out = null;
        for (int i = 0; i < data.getEndpointCount(); i++) {
            UsbEndpoint e = data.getEndpoint(i);
            if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (e.getDirection() == UsbConstants.USB_DIR_IN) in = e; else out = e;
        }
        if (in == null || out == null) throw new IOException("no bulk endpoints");
        UsbDeviceConnection conn = usb.openDevice(d);
        if (conn == null) throw new IOException("open failed");
        if ((ctrl != null && !conn.claimInterface(ctrl, true)) || !conn.claimInterface(data, true)) {
            conn.close();
            throw new IOException("claim failed");
        }
        if (ctrl != null) {
            byte[] lineCoding = {0x00, (byte) 0xC2, 0x01, 0x00, 0, 0, 8}; // 115200 8N1
            conn.controlTransfer(0x21, 0x20, 0, ctrl.getId(), lineCoding, 7, 500);
            conn.controlTransfer(0x21, 0x22, 0x03, ctrl.getId(), null, 0, 500); // DTR + RTS
        }
        return new CatPort(conn, ctrl, data, in, out);
    }

    void write(String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        if (conn.bulkTransfer(out, b, b.length, 300) != b.length) throw new IOException("write failed");
    }

    /** Sends a command and returns whatever came back up to the first ';' (may be empty). */
    String query(String cmd, int timeoutMs) throws IOException {
        conn.bulkTransfer(in, buf, buf.length, 5); // drain stale bytes
        write(cmd);
        StringBuilder sb = new StringBuilder();
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end && sb.indexOf(";") < 0) {
            int r = conn.bulkTransfer(in, buf, buf.length, 50);
            if (r > 0) sb.append(new String(buf, 0, r, StandardCharsets.US_ASCII));
        }
        return sb.toString();
    }

    void close() {
        try {
            conn.releaseInterface(data);
            if (ctrl != null) conn.releaseInterface(ctrl);
        } catch (Exception ignored) {
        }
        conn.close();
    }
}
