package com.akto.dto;

import java.util.Date;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A skill of one device that was validated and published, in one version. Devices without the Akto agent
 * keep no state, so their scans look here for the skills whose text Akto still needs.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class CheckedSkill {

    public static final String EXPIRES_AT = "expiresAt";

    private String id; // "<accountId>:<key>"; the key is the scanner's, for device, agent, path and content
    private Date expiresAt; // Mongo deletes the row after this, and the skill is checked again
}
