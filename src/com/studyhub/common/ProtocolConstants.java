package com.studyhub.common;

/**
 * Protocol delimiters, message prefixes, room definitions, and user roles
 * across the Collaborative Study Hub ecosystem.
 */
public final class ProtocolConstants {

    private ProtocolConstants() {}

    public static final String DELIMITER = "|";
    public static final String DELIMITER_REGEX = "\\|";

    // Standard Study Rooms
    public static final String[] DEFAULT_ROOMS = {
        "#general",
        "#network-programming",
        "#algorithms",
        "#exam-prep"
    };

    // User Roles
    public static final String ROLE_STUDENT = "STUDENT";
    public static final String ROLE_MODERATOR = "MODERATOR";

    /**
     * Room names: '#' followed by 1-32 letters, digits, '-' or '_'. Keeping the character set
     * filesystem-safe means two distinct rooms can never map to the same history_<room>.log.
     */
    public static final String ROOM_NAME_REGEX = "#[A-Za-z0-9_-]{1,32}";

    // TLS Auth Protocol Commands (Port 9443)
    public static final String CMD_AUTH = "AUTH";
    public static final String RESP_AUTH_OK = "AUTH_OK";
    public static final String RESP_AUTH_FAIL = "AUTH_FAIL";

    // Self-service student registration (Port 9443, same TLS session)
    public static final String CMD_REGISTER = "REGISTER";
    public static final String RESP_REG_OK = "REG_OK";
    public static final String RESP_REG_FAIL = "REG_FAIL";

    // Password change (Port 9443, same TLS session)
    public static final String CMD_CHANGE_PASS = "CHANGE_PASS";
    public static final String RESP_PASS_OK = "PASS_OK";
    public static final String RESP_PASS_FAIL = "PASS_FAIL";

    // NIO Chat Commands (Port 9000)
    public static final String CMD_HELLO = "HELLO";
    public static final String CMD_JOIN = "JOIN";
    public static final String CMD_MSG = "MSG";
    public static final String CMD_DM = "DM";
    public static final String CMD_LEAVE = "LEAVE";

    // NIO Commands added for the persistent / collaborative upgrades
    public static final String CMD_HISTORY = "HISTORY";            // request replay of a room transcript
    public static final String CMD_CREATE_ROOM = "CREATE_ROOM";    // CREATE_ROOM|<room>|<topic>
    public static final String CMD_DELETE_FILE = "DELETE_FILE";    // DELETE_FILE|<room>|<escaped filename> (uploader or moderator)
    public static final String CMD_PIN = "PIN";                    // PIN|<room>|<payload> (empty payload = unpin)
    public static final String CMD_SET_TOPIC = "SET_TOPIC";        // SET_TOPIC|<room>|<topic>
    public static final String CMD_LINK_PREVIEW = "LINK_PREVIEW";  // LINK_PREVIEW|<room>|<url>
    public static final String CMD_DM_HISTORY = "DM_HISTORY";      // DM_HISTORY|<peerUsername>

    // Phase 3 collaborative study commands
    public static final String CMD_TIMER = "TIMER";                // TIMER|<room>|<START|PAUSE|RESET>|<durationSec>|<label>
    public static final String CMD_POLL_CREATE = "POLL_CREATE";    // POLL_CREATE|<room>|<question>|<correctIdx>|<opt1>|<opt2>...
    public static final String CMD_POLL_VOTE = "POLL_VOTE";        // POLL_VOTE|<room>|<pollId>|<optIdx>
    public static final String CMD_TASK_ADD = "TASK_ADD";          // TASK_ADD|<room>|<text>
    public static final String CMD_TASK_TOGGLE = "TASK_TOGGLE";    // TASK_TOGGLE|<room>|<taskId>
    public static final String CMD_TASK_DELETE = "TASK_DELETE";    // TASK_DELETE|<room>|<taskId>
    public static final String CMD_WB_STROKE = "WB_STROKE";        // WB_STROKE|<room>|<colorHex>|<width>|<points>
    public static final String CMD_WB_CLEAR = "WB_CLEAR";          // WB_CLEAR|<room>
    public static final String CMD_WB_SYNC = "WB_SYNC";            // WB_SYNC|<room>

    // NIO Server Broadcast Types
    public static final String EVT_CHAT = "CHAT";
    public static final String EVT_USER_LIST = "USER_LIST";
    public static final String EVT_LINK_CARD = "LINK_CARD";
    public static final String EVT_FILE_ADDED = "FILE_ADDED";
    public static final String EVT_FILE_REMOVED = "FILE_REMOVED";   // FILE_REMOVED|<room>|<escaped filename>|<deletedBy>
    public static final String EVT_PRESENCE_UPDATE = "PRESENCE_UPDATE";
    public static final String EVT_SYSTEM = "SYSTEM";
    public static final String EVT_ROOM_ACTIVITY = "ROOM_ACTIVITY"; // ROOM_ACTIVITY|<room>|<sender>

    // Phase 3 collaborative study events
    public static final String EVT_TIMER_SYNC = "TIMER_SYNC";       // TIMER_SYNC|<room>|<state>|<endEpochMs>|<remainingSec>|<label>
    public static final String EVT_POLL_UPDATE = "POLL_UPDATE";     // POLL_UPDATE|<room>|<pollId>|<creator>|<question>|<correctIdx>|<optCount>|<opt:votes>...|<myVote>
    public static final String EVT_TASK_LIST = "TASK_LIST";         // TASK_LIST|<room>|<count>|<taskEntry>...
    public static final String EVT_WB_STROKE = "WB_STROKE";         // WB_WB_STROKE|<room>|<colorHex>|<width>|<points>
    public static final String EVT_WB_CLEAR = "WB_CLEAR";           // WB_CLEAR|<room>

    // NIO Server Broadcast Types added for the persistent / collaborative upgrades
    public static final String EVT_HISTORY_BATCH = "HISTORY_BATCH"; // HISTORY_BATCH|<room>|<count>|<entry>|...
    public static final String EVT_ROOM_LIST = "ROOM_LIST";         // ROOM_LIST|<room>:<topic>|...
    public static final String EVT_PINNED = "PINNED";               // PINNED|<room>|<payload>
    public static final String EVT_VAULT_LIST = "VAULT_LIST";       // VAULT_LIST|<room>|<fileId>|<orig>|<stored>|<size>|<sha>|<uploader>|<ts>

    // File Transfer Protocol Commands (Port 9005)
    public static final String CMD_UPLOAD = "UPLOAD";
    public static final String RESP_UPLOAD_OK = "UPLOAD_OK";
    public static final String RESP_UPLOAD_TAMPERED = "UPLOAD_TAMPERED";
    public static final String RESP_UPLOAD_FAIL = "UPLOAD_FAIL";

    public static final String CMD_DOWNLOAD = "DOWNLOAD";
    public static final String RESP_DOWNLOAD_OK = "DOWNLOAD_OK";
    public static final String RESP_DOWNLOAD_FAIL = "DOWNLOAD_FAIL";

    // UDP Protocols
    public static final String UDP_BEACON_HEADER = "BEACON"; // Port 9876
    public static final String UDP_PULSE_HEADER = "PULSE";   // Port 9877

    // Presence Statuses
    public static final String STATUS_ONLINE = "ONLINE";
    public static final String STATUS_TYPING = "TYPING";
    public static final String STATUS_IDLE = "IDLE";

    // Live study statuses selectable from the user profile bar (broadcast via UDP PULSE 9877)
    public static final String STATUS_AVAILABLE = "AVAILABLE";   // "Available"
    public static final String STATUS_FOCUS = "FOCUS";           // "Focusing / Do Not Disturb"
    public static final String STATUS_LAB = "IN_LAB";            // "In Lab"

    public static final String[] SELECTABLE_STATUSES = {STATUS_AVAILABLE, STATUS_FOCUS, STATUS_LAB};

    public static String describeStatus(String status) {
        if (status == null) return "Online";
        if (STATUS_TYPING.equalsIgnoreCase(status)) return "typing...";
        if (STATUS_FOCUS.equalsIgnoreCase(status)) return "Focusing / DND";
        if (STATUS_LAB.equalsIgnoreCase(status)) return "In Lab";
        if (STATUS_AVAILABLE.equalsIgnoreCase(status)) return "Available";
        if (STATUS_IDLE.equalsIgnoreCase(status)) return "Idle";
        return "Online";
    }

    // Payload Encryption Flags
    public static final String ENC_PLAIN = "PLAIN";
    public static final String ENC_AES = "AES";

    // Append-only history record kinds (data/history_<room>.log)
    public static final String HIST_MSG = "MSG";
    public static final String HIST_LINK = "LINK";
    public static final String HIST_FILE = "FILE";
    public static final String HIST_FILE_REMOVED = "FILE_REMOVED"; // payload: escaped filename
    public static final String HIST_SYSTEM = "SYSTEM";
}
