# Loja com api em java 

Projeto simples de loja virtual com:

- front-end em `HTML`, `CSS` e `JavaScript`
- back-end em `Java`
- catálogo de produtos
- login e cadastro
- alteração de senha
- carrinho e finalização de pedido
- painel administrativo para criar e editar produtos

## Como rodar

1. Compilar:

```powershell
javac -encoding UTF-8 -d bin src\App.java
```

2. Executar:

```powershell
java -cp bin App
```

3. Abrir no navegador:

```text
http://localhost:8080
```

## Acesso administrador

- e-mail: `admin@lojajava.com`
- senha: ``admin123

## Estrutura

- `src/App.java`: servidor HTTP, APIs e regras da loja
- `src/static/index.html`: interface principal
- `src/static/styles.css`: visual da loja
- `src/static/app.js`: integração do front-end com as APIs
