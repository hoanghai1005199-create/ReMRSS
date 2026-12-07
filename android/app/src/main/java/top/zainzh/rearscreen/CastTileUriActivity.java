package top.zainzh.rearscreen;

/** Private trampoline for the system tile's user-initiated URI command. */
public final class CastTileUriActivity extends UriReceiverActivity {
    @Override protected boolean isTrustedCastTileRoute() { return true; }
}
