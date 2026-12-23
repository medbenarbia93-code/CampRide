package tn.esprit.campride.camping.service;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.camping.dto.Dtos.LieuRequest;
import tn.esprit.campride.camping.dto.Dtos.LieuResponse;
import tn.esprit.campride.camping.entity.LieuCamping;
import tn.esprit.campride.camping.repository.LieuRepository;

import java.util.List;

@Service
public class LieuService {

    private final LieuRepository lieux;

    public LieuService(LieuRepository lieux) {
        this.lieux = lieux;
    }

    @Transactional
    public LieuResponse ajouter(LieuRequest r) {
        return LieuResponse.de(lieux.save(new LieuCamping(r.nom().strip(), r.region().strip(), r.latitude(),
                r.longitude(), r.informations())));
    }

    @Transactional(readOnly = true)
    public List<LieuResponse> lister() {
        return lieux.findAll(Sort.by("nom")).stream().map(LieuResponse::de).toList();
    }
}
