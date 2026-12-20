package be.pasto;

interface VoiceProvider {
    record Call(String id, String answer) {}

    boolean configured();
    Call connect(String offer);
    void hangUp(String callId);
}
