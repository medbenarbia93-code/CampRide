package tn.esprit.campride.camping.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.camping.dto.Dtos.LieuRequest;
import tn.esprit.campride.camping.dto.Dtos.LieuResponse;
import tn.esprit.campride.camping.service.LieuService;

import java.util.List;

@RestController
@RequestMapping("/api/lieux")
public class LieuController {

    private final LieuService lieux;

    public LieuController(LieuService lieux) {
        this.lieux = lieux;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public LieuResponse ajouter(@Valid @RequestBody LieuRequest requete) {
        return lieux.ajouter(requete);
    }

    @GetMapping
    public List<LieuResponse> lister() {
        return lieux.lister();
    }
}
