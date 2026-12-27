package com.example.freightaudit.audit.web;

import java.io.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.apache.commons.csv.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.web.multipart.MultipartFile;

public final class WorkbookInput {
    private WorkbookInput(){}
    public static String csv(MultipartFile file){
        try {
            // Check the expanded size before constructing any workbook objects.
            try(var zip=new ZipInputStream(file.getInputStream())){
                int count=0,total=0;
                byte[] buffer=new byte[8192];
                for(var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry()){
                    if(++count>256||entry.getName().endsWith("vbaProject.bin"))throw new IOException();
                    int n;
                    while((n=zip.read(buffer))!=-1)if((total+=n)>8*1024*1024)throw new IOException();
                }
                if(count==0)throw new IOException();
            }
            StringWriter out=new StringWriter();
            try(var input=file.getInputStream();var book=new XSSFWorkbook(input);
                var csv=new CSVPrinter(out,CSVFormat.DEFAULT)){
                if(book.getNumberOfSheets()!=1||!book.getExternalLinksTable().isEmpty()||book.isMacroEnabled())
                    throw new IllegalArgumentException("请上传只有一张工作表且无宏、无外部链接的 XLSX");
                Sheet sheet=book.getSheetAt(0);
                DataFormatter formatter=new DataFormatter(Locale.ROOT);
                int index=0;
                for(Row row:sheet){
                    if(index++!=row.getRowNum()||index>20001||row.getLastCellNum()>12)throw new IllegalArgumentException("工作表不能有空行，最多 2 万条数据、12 列");
                    for(int col=0;col<row.getLastCellNum();col++){
                        var cell=row.getCell(col);
                        if(cell==null){csv.print("");continue;}
                        if(cell.getCellType()==CellType.FORMULA||cell.getCellType()==CellType.ERROR)
                            throw new IllegalArgumentException("第 "+index+" 行包含公式或错误，请粘贴为值");
                        if(cell.getCellType()==CellType.NUMERIC){
                            if(DateUtil.isCellDateFormatted(cell))csv.print(cell.getLocalDateTimeCellValue().toLocalDate());
                            else csv.print(java.math.BigDecimal.valueOf(cell.getNumericCellValue()).toBigIntegerExact());
                        }else csv.print(formatter.formatCellValue(cell));
                    }
                    csv.println();
                }
            }
            return out.toString();
        }catch(IllegalArgumentException e){throw e;}
        catch(Exception e){throw new IllegalArgumentException("无法读取 XLSX，请检查文件、整数金额和解压大小（上限 8 MB）");}
    }
}
