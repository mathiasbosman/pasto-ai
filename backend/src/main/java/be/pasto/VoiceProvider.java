package be.pasto;

interface VoiceProvider {
    record Call(String id, String answer) {}

    enum FailureReason { CREDENTIALS, CONFIGURATION, OFFER_REJECTED, RATE_LIMIT, QUOTA, NETWORK, TIMEOUT, UNAVAILABLE }

    final class Failure extends RuntimeException {
        private final FailureReason reason;

        Failure(FailureReason reason) {
            super(reason.name());
            this.reason = reason;
        }

        FailureReason reason() {
            return reason;
        }
    }

    boolean configured();
    void testConnection();
    Call connect(String offer);
    void hangUp(String callId);
}
