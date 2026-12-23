package tn.esprit.campride.carpooling.enums;

public enum StatutOutbox {
    /** Waiting to be (re)published; failed attempts stay here with a later nextAttemptAt. */
    EN_ATTENTE,
    /** Positively confirmed by the broker and routed to at least one queue. */
    ENVOYE
}
