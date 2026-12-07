package dev.ledger.reports;

import dev.ledger.reconciliation.ReconciliationService.Status;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class ReconciliationController {
    private final ReportImporter importer;
    private final Reports reports;
    public ReconciliationController(ReportImporter importer,Reports reports) {
        this.importer = importer;
        this.reports = reports;
    }

    @GetMapping("/") String uploadForm() { return "upload"; }

    @PostMapping("/api/reports") @ResponseBody
    ResponseEntity<?> upload(@RequestParam MultipartFile store,@RequestParam MultipartFile provider) throws IOException {
        UUID id = create(store,provider);
        String url = "/reports/"+id;
        return ResponseEntity.ok().location(URI.create(url)).body(Map.of("id",id,"url",url));
    }

    @PostMapping("/reports")
    ResponseEntity<Void> submit(@RequestParam MultipartFile store,@RequestParam MultipartFile provider) throws IOException {
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create("/reports/"+create(store,provider))).build();
    }

    private UUID create(MultipartFile store,MultipartFile provider) throws IOException {
        for (var file : new MultipartFile[]{store,provider})
            if (file.isEmpty() && (file.getOriginalFilename()==null || file.getOriginalFilename().isEmpty()))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Выберите оба файла");
        return importer.upload(store,provider);
    }

    @GetMapping("/api/reports/{id}") @ResponseBody
    Reports.Page api(@PathVariable UUID id,@RequestParam(defaultValue="") String status,
            @RequestParam(defaultValue="") String q,@RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="25") int size) {
        return reports.page(id,status,q,page,size);
    }

    @GetMapping("/api/reports/{id}/items/{number}") @ResponseBody
    Reports.Detail detail(@PathVariable UUID id,@PathVariable int number) { return reports.detail(id,number); }

    @GetMapping("/reports/{id}")
    String report(@PathVariable UUID id,@RequestParam(defaultValue="") String status,@RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="25") int size,
            @RequestParam(required=false) Integer item, Model model) {
        var result = reports.page(id,status,q,page,size);
        model.addAttribute("result",result);
        model.addAttribute("summary",result.summary());
        model.addAttribute("createdLocal",result.summary().createdAt().atZoneSameInstant(java.time.ZoneId.of("Europe/Moscow")));
        model.addAttribute("status",status);
        model.addAttribute("q",q);
        model.addAttribute("statuses",Status.values());
        if (item != null) model.addAttribute("detail",reports.detail(id,item));
        return "report";
    }

    @ModelAttribute("money")
    public MoneyFormat money() { return new MoneyFormat(); }

    public static class MoneyFormat {
        public String value(BigDecimal number) {
            var format = NumberFormat.getNumberInstance(Locale.forLanguageTag("ru-RU"));
            format.setMinimumFractionDigits(2);
            format.setMaximumFractionDigits(2);
            return format.format(number.abs());
        }
        public String signed(BigDecimal number) {
            return (number.signum()<0 ? "−" : number.signum()>0 ? "+" : "") + value(number);
        }
    }
}
