# 参考与第三方来源

迁移业务参考：[Python仓库](https://github.com/hchai4/freight-billing-audit-pipeline)，提交c214bfc7780acecb14b2b92fc4e535a3acf675a4；[dbt仓库](https://github.com/hchai4/freight-billing-audit-pipeline-dbt)，提交0ce4a89ce8fa7037274d83bb24a175c224b78596。Java实现与测试在独立目录，冻结样例来自原生成器，不能将其来源写成真实企业账单。

本地检索两个仓库未找到LICENSE/NOTICE文件；当前不添加一个假定覆盖上游内容的开源许可证。发外或商业再分发前须核清来源授权。

OpenNLP工具为Apache项目；英文姓名模型使用[历史模型页面](https://opennlp.sourceforge.net/models-1.5/)列出的`en-ner-person.bin`，下载源为[SourceForge](https://sourceforge.net/projects/opennlp/files/models-1.5/en-ner-person.bin/download)，备用为Apache nightlies。模型SHA256为`687a9263d96b37fced707c9f2ac0560f9edaf54658856395555901924f64dbe4`。模型文件不提交Git。下载页面和工具项目身份不足以单独证明历史训练数据及模型的任意商用授权，本次未作该结论。

Java依赖由pom及BOM锁定，实际依赖清单由`mvn dependency:tree`生成。Spring、PDFBox、OpenNLP、Commons CSV等保留其各自上游许可；PostgreSQL、JDK、Jaeger与Prometheus遵循各自发行许可，不能替它们重新授权。

配置依据：[Spring Boot Batch自动配置](https://docs.spring.io/spring-boot/4.1/reference/io/spring-batch.html)、[Spring Batch JDBC仓库](https://docs.spring.io/spring-batch/reference/6.0/job/configuring-repository.html)。本工程显式使用batch-jdbc starter，以便检查点和执行元数据跨进程保留。
