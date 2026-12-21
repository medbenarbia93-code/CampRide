package tn.esprit.campride.user.dto;

/** Partial update: an omitted telephone is kept, an explicit null or blank one removes it. */
public class ModificationProfilRequestDTO extends TelephoneDTO {

    private boolean telephoneFourni;

    @Override
    public void setTelephone(String telephone) {
        super.setTelephone(telephone);
        telephoneFourni = true;
    }

    /** Deliberately not a bean getter, which would make Jackson accept a "telephoneFourni" field. */
    public boolean telephoneFourni() {
        return telephoneFourni;
    }
}
