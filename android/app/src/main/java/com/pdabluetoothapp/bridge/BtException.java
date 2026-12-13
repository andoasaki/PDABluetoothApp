package com.pdabluetoothapp.bridge;

/**
 * Bluetooth操作の失敗を「どの段階で失敗したか」付きで表現します。
 * stage の例: permission / scan / connect / discover / send / receive / pair / timeout
 */
public class BtException extends Exception {

    private final String stage;

    public BtException(String stage, String message) {
        super(message);
        this.stage = stage;
    }

    public BtException(String stage, String message, Throwable cause) {
        super(message, cause);
        this.stage = stage;
    }

    public String getStage() {
        return stage;
    }
}
