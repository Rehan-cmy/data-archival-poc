package com.lifetrenz.darp.web;

import com.lifetrenz.darp.catalog.CatalogService;
import com.lifetrenz.darp.catalog.CatalogViews;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CatalogController {

    private final CatalogService service;

    public CatalogController(CatalogService service) {
        this.service = service;
    }

    @GetMapping("/environments/{environmentId}/available-objects")
    public List<CatalogViews.AvailableView> available(@PathVariable long environmentId, @RequestParam long databaseId) {
        return service.available(environmentId, databaseId);
    }

    /** 201 for a new registration, 200 with the existing object when it was already registered. */
    @PostMapping("/environments/{environmentId}/data-objects")
    public ResponseEntity<CatalogViews.ObjectView> register(@PathVariable long environmentId,
                                                            @RequestBody(required = false) CatalogViews.RegisterRequest request) {
        CatalogService.RegisterResult r = service.register(environmentId, request);
        return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK).body(r.object());
    }

    @GetMapping("/environments/{environmentId}/data-objects")
    public List<CatalogViews.ObjectView> list(@PathVariable long environmentId, @RequestParam(required = false) Long databaseId) {
        return service.list(environmentId, databaseId);
    }

    @GetMapping("/data-objects/{objectId}")
    public CatalogViews.ObjectDetailView detail(@PathVariable long objectId) {
        return service.detail(objectId);
    }

    @GetMapping("/data-objects/{objectId}/schema")
    public CatalogViews.SchemaView schema(@PathVariable long objectId, @RequestParam(required = false) Integer version) {
        return service.schema(objectId, version);
    }

    @PostMapping("/data-objects/{objectId}/schema-refresh")
    public CatalogViews.RefreshView refresh(@PathVariable long objectId) {
        return service.refresh(objectId);
    }
}
