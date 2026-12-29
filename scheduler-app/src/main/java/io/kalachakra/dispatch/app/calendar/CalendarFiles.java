package io.kalachakra.dispatch.app.calendar;

import io.kalachakra.dispatch.domain.calendar.CalendarInput;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.time.*;
import java.util.*;
import org.apache.commons.csv.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.openxml4j.util.ZipSecureFile;

/** File import/export. No formulas/macros are evaluated; spreadsheet data is untrusted. */
public final class CalendarFiles {
    static final int MAX_ROWS=10000;
    static final int MAX_BYTES=2*1024*1024;
    private static final List<String> PROPERTIES=List.of("Calendar ID","Calendar Name","Tenant","Version","Effective From","Effective To","Working Days","Fiscal Year Start");
    private static final List<String> HEADERS=List.of("Date","Day Type","Description");
    static {ZipSecureFile.setMaxEntrySize(20L*1024*1024);ZipSecureFile.setMaxTextSize(10L*1024*1024);}
    private CalendarFiles(){}
    private static byte[] bounded(InputStream input)throws IOException{
        byte[] bytes=input.readNBytes(MAX_BYTES+1);
        if(bytes.length==0||bytes.length>MAX_BYTES)throw new IllegalArgumentException("File must be 1 byte to 2 MiB");
        return bytes;
    }
    private static String text(Cell cell){
        if(cell==null||cell.getCellType()==CellType.BLANK)return "";
        return switch(cell.getCellType()){
            case STRING -> cell.getStringCellValue().strip();
            case NUMERIC -> {
                if(DateUtil.isCellDateFormatted(cell))yield cell.getLocalDateTimeCellValue().toLocalDate().toString();
                double n=cell.getNumericCellValue();if(n!=Math.rint(n)||n>Integer.MAX_VALUE||n<Integer.MIN_VALUE)throw new IllegalArgumentException("Expected integer at "+cell.getAddress());
                yield Long.toString((long)n);
            }
            default -> throw new IllegalArgumentException("Only literal text, dates or integers allowed at "+cell.getAddress());
        };
    }
    private static String value(Row row,int col){return row==null?"":text(row.getCell(col));}
    private static LocalDate date(String s){return s.isBlank()?null:LocalDate.parse(s);}
    private static CalendarInput.ExceptionDate exception(String date,String type,String description,int line){
        if(date.isBlank()||type.isBlank())throw new IllegalArgumentException("Date and day type are required at row "+line);
        try{return new CalendarInput.ExceptionDate(LocalDate.parse(date),CalendarInput.DayType.valueOf(type.toUpperCase(Locale.ROOT)),description);}
        catch(RuntimeException ex){throw new IllegalArgumentException("Invalid date or day type at row "+line+" (use YYYY-MM-DD, NON_WORKING or WORKING)");}
    }
    public static CalendarInput readXlsx(InputStream input,String tenant)throws IOException{
        try(var w=new XSSFWorkbook(new ByteArrayInputStream(bounded(input)))){
            var def=w.getSheet("Calendar Definition");var exc=w.getSheet("Calendar Exceptions");
            if(def==null||exc==null)throw new IllegalArgumentException("Required sheets: Calendar Definition and Calendar Exceptions");
            if(!"Property".equals(value(def.getRow(0),0))||!"Value".equals(value(def.getRow(0),1)))throw new IllegalArgumentException("Invalid calendar definition headers");
            if(def.getLastRowNum()>100||exc.getLastRowNum()>MAX_ROWS)throw new IllegalArgumentException("Workbook row limit exceeded");
            var map=new HashMap<String,String>();
            for(int i=1;i<=def.getLastRowNum();i++){
                var r=def.getRow(i);var key=value(r,0);var val=value(r,1);
                if(key.isBlank()&&val.isBlank())continue;
                if(!PROPERTIES.contains(key)||map.putIfAbsent(key,val)!=null)throw new IllegalArgumentException("Unknown or duplicate calendar property at row "+(i+1));
            }
            if(!map.keySet().containsAll(PROPERTIES))throw new IllegalArgumentException("Missing calendar definition properties");
            if(!tenant.equals(map.get("Tenant")))throw new IllegalArgumentException("Workbook tenant does not match requested tenant");
            for(int i=0;i<HEADERS.size();i++)if(!HEADERS.get(i).equals(value(exc.getRow(0),i)))throw new IllegalArgumentException("Invalid exception headers");
            var items=new ArrayList<CalendarInput.ExceptionDate>();
            for(int i=1;i<=exc.getLastRowNum();i++){
                var r=exc.getRow(i);String dt=value(r,0),type=value(r,1),desc=value(r,2);
                if(dt.isBlank()&&type.isBlank()&&desc.isBlank())continue;
                items.add(exception(dt,type,desc,i+1));
            }
            var days=EnumSet.noneOf(DayOfWeek.class);
            for(var token:map.get("Working Days").split(","))if(!days.add(DayOfWeek.valueOf(token.strip().toUpperCase(Locale.ROOT))))throw new IllegalArgumentException("Duplicate working weekday");
            return new CalendarInput(map.get("Calendar ID"),Integer.parseInt(map.get("Version")),map.get("Calendar Name"),date(map.get("Effective From")),date(map.get("Effective To")),days,Integer.parseInt(map.get("Fiscal Year Start")),items);
        }catch(org.apache.poi.openxml4j.exceptions.NotOfficeXmlFileException|org.apache.poi.ooxml.POIXMLException ex){throw new IllegalArgumentException("Expected a valid .xlsx workbook");}
    }
    public static CalendarInput readCsv(InputStream input, CalendarInput definition)throws IOException{
        byte[] raw=bounded(input);
        String utf8=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
        if(utf8.startsWith("\uFEFF"))utf8=utf8.substring(1);
        // Exact three-column format with standard RFC 4180 quoting.
        var format=CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true).get();
        var items=new ArrayList<CalendarInput.ExceptionDate>();
        try(var parser=format.parse(new StringReader(utf8))){
            if(!parser.getHeaderNames().equals(HEADERS))throw new IllegalArgumentException("Expected CSV headers Date,Day Type,Description");
            for(var row:parser){
                if(items.size()>=MAX_ROWS||row.size()!=3)throw new IllegalArgumentException("Invalid CSV width or row limit");
                items.add(exception(row.get(0).strip(),row.get(1).strip(),row.get(2).strip(),(int)row.getRecordNumber()+1));
            }
        }
        return new CalendarInput(definition.id(),definition.version(),definition.name(),definition.effectiveFrom(),definition.effectiveTo(),definition.workingDays(),definition.fiscalYearStartMonth(),items);
    }
    private static String string(Object value){return value==null?"":value.toString();}
    public static byte[] xlsx(CalendarInput definition,String tenant)throws IOException{
        try(var workbook=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var def=workbook.createSheet("Calendar Definition");var exc=workbook.createSheet("Calendar Exceptions");
            var base=workbook.createCellStyle();var font=workbook.createFont();font.setFontName("Calibri");font.setFontHeightInPoints((short)11);base.setFont(font);base.setVerticalAlignment(VerticalAlignment.CENTER);
            var head=workbook.createCellStyle();var bold=workbook.createFont();bold.setBold(true);bold.setColor(IndexedColors.WHITE.getIndex());bold.setFontName("Calibri");bold.setFontHeightInPoints((short)11);head.setFont(bold);head.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());head.setFillPattern(FillPatternType.SOLID_FOREGROUND);head.setVerticalAlignment(VerticalAlignment.CENTER);
            row(def,0,head,List.of("Property","Value"));
            var days=definition.workingDays().stream().sorted().map(Enum::name).toList();
            var values=List.of(string(definition.id()),string(definition.name()),tenant,string(definition.version()),string(definition.effectiveFrom()),string(definition.effectiveTo()),String.join(",",days),string(definition.fiscalYearStartMonth()));
            for(int i=0;i<PROPERTIES.size();i++)row(def,i+1,base,List.of(PROPERTIES.get(i),values.get(i)));
            def.setColumnWidth(0,24*256);def.setColumnWidth(1,80*256);def.createFreezePane(0,1);
            row(exc,0,head,HEADERS);
            int n=1;for(var item:definition.exceptions())row(exc,n++,base,List.of(item.date().toString(),item.type().name(),string(item.description())));
            exc.setColumnWidth(0,18*256);exc.setColumnWidth(1,22*256);exc.setColumnWidth(2,70*256);exc.createFreezePane(0,1);
            var helper=exc.getDataValidationHelper();var validation=helper.createValidation(helper.createExplicitListConstraint(new String[]{"NON_WORKING","WORKING"}),new CellRangeAddressList(1,MAX_ROWS,1,1));
            validation.setShowErrorBox(true);validation.setErrorStyle(DataValidation.ErrorStyle.STOP);validation.createErrorBox("Invalid day type","Choose NON_WORKING or WORKING");exc.addValidationData(validation);
            workbook.write(out);return out.toByteArray();
        }
    }
    private static void row(Sheet sheet,int i,CellStyle style,List<String> values){
        var row=sheet.createRow(i);row.setHeightInPoints(18);
        for(int n=0;n<values.size();n++){var cell=row.createCell(n,CellType.STRING);cell.setCellValue(values.get(n));cell.setCellStyle(style);}
    }
    public static byte[] csv(CalendarInput input)throws IOException{
        var writer=new StringWriter();
        try(var printer=new CSVPrinter(writer,CSVFormat.RFC4180)){
            printer.printRecord(HEADERS);
            for(var e:input.exceptions()){
                var desc=string(e.description());
                // Prevent spreadsheet formula execution when opening exported CSV.
                if(desc.matches("(?s)^[\\s]*[=+@-].*")||desc.startsWith("\t")||desc.startsWith("\r")||desc.startsWith("\n"))desc="'"+desc;
                printer.printRecord(e.date(),e.type(),desc);
            }
        }
        return writer.toString().getBytes(StandardCharsets.UTF_8);
    }
}
