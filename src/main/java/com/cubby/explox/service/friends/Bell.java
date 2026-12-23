package com.cubby.explox.service.friends;

import com.cubby.explox.domain.Rejected;
import com.cubby.explox.service.live.MailboxService;
import com.cubby.explox.service.social.TalkRules;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Tells a player's game by letter that there is something to look at. The letter holds no words, only who it was. */
public final class Bell {
    private static final Logger LOG = LoggerFactory.getLogger(Bell.class);

    private final MailboxService boxes;
    private final TalkRules talk;

    public Bell(MailboxService boxes, TalkRules talk) {
        this.boxes = boxes;
        this.talk = talk;
    }

    /** Somebody who switched chat off is left in peace. */
    void ring(String to, String kind, String from) {
        if (!talk.listens(to)) return;
        try {
            boxes.deliver(to, kind, from, null);
        } catch (Rejected full) {
            // It is all stored, so they find it the next time they look.
            LOG.warn("a letter to a friend could not be delivered: {}", full.error());
        }
    }
}
