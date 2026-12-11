package org.broadinstitute.consent.http.models.tdr;

import java.util.List;

/**
 * An approved user with the NIH account linked to their DUOS user now and the NIH accounts their
 * approved DARs hold for them.
 *
 * @param email The approved user's email
 * @param nihUsername The NIH account linked to the DUOS user with this email, if there is one
 * @param nihLinkExpiration ISO-8601 expiration of that link. Only set when {@code nihUsername} is
 *     the same as one or more of {@code darNihAccounts}
 * @param darNihAccounts One entry per approved DAR and distinct account
 */
public record ApprovedUserWithNihAccounts(
    String email,
    String nihUsername,
    String nihLinkExpiration,
    List<DarNihAccount> darNihAccounts) {}
