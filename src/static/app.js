const state = {
    token: localStorage.getItem("store_token") || "",
    user: JSON.parse(localStorage.getItem("store_user") || "null"),
    products: [],
    cart: []
};

const productsList = document.getElementById("productsList");
const cartItems = document.getElementById("cartItems");
const cartTotal = document.getElementById("cartTotal");
const sessionStatus = document.getElementById("sessionStatus");
const adminPanel = document.getElementById("adminPanel");
const logoutButton = document.getElementById("logoutButton");
const toast = document.getElementById("toast");

document.getElementById("loginForm").addEventListener("submit", onLogin);
document.getElementById("registerForm").addEventListener("submit", onRegister);
document.getElementById("passwordForm").addEventListener("submit", onChangePassword);
document.getElementById("productForm").addEventListener("submit", onSaveProduct);
document.getElementById("checkoutButton").addEventListener("click", onCheckout);
logoutButton.addEventListener("click", logout);

boot();

async function boot() {
    renderSession();
    await loadProducts();
    if (state.token) {
        try {
            const session = await api("/api/me");
            state.user = session;
            persistSession();
        } catch (error) {
            logout();
        }
    }
    renderSession();
    renderCart();
}

async function loadProducts() {
    state.products = await api("/api/products");
    renderProducts();
}

function renderProducts() {
    productsList.innerHTML = "";
    state.products.forEach((product) => {
        const article = document.createElement("article");
        article.className = "card product-card";
        article.innerHTML = `
            <div class="product-meta">
                <span>${product.category}</span>
                <span>Estoque: ${product.stock}</span>
            </div>
            <h3>${product.name}</h3>
            <p>${product.description}</p>
            <strong class="price">${formatCurrency(product.price)}</strong>
            <button class="primary-button">Adicionar à lojinha</button>
        `;

        article.querySelector("button").addEventListener("click", () => addToCart(product.id));
        article.addEventListener("dblclick", () => fillAdminForm(product));
        productsList.appendChild(article);
    });
}

function renderCart() {
    cartItems.innerHTML = "";
    if (state.cart.length === 0) {
        cartItems.innerHTML = `<p class="empty-state">Seu carrinho está vazio no momento.</p>`;
        cartTotal.textContent = "Total: R$ 0,00";
        return;
    }

    let total = 0;
    state.cart.forEach((productId, index) => {
        const product = state.products.find((item) => item.id === productId);
        if (!product) {
            return;
        }
        total += product.price;
        const item = document.createElement("div");
        item.className = "cart-item";
        item.innerHTML = `
            <div>
                <strong>${product.name}</strong>
                <div>${formatCurrency(product.price)}</div>
            </div>
            <button class="ghost-button">Remover</button>
        `;
        item.querySelector("button").addEventListener("click", () => {
            state.cart.splice(index, 1);
            renderCart();
        });
        cartItems.appendChild(item);
    });

    cartTotal.textContent = `Total: ${formatCurrency(total)}`;
}

function renderSession() {
    if (!state.user) {
        sessionStatus.textContent = "Visitante";
        logoutButton.classList.add("hidden");
        adminPanel.classList.add("hidden");
        return;
    }

    sessionStatus.textContent = `${state.user.name}${state.user.admin ? " · Admin" : ""}`;
    logoutButton.classList.remove("hidden");
    adminPanel.classList.toggle("hidden", !state.user.admin);
}

function addToCart(productId) {
    const product = state.products.find((item) => item.id === productId);
    if (!product) {
        return;
    }
    if (product.stock <= 0) {
        showToast("Esse produto está sem estoque.");
        return;
    }
    state.cart.push(productId);
    renderCart();
    showToast(`${product.name} adicionado ao carrinho.`);
}

async function onLogin(event) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const payload = Object.fromEntries(form.entries());

    const response = await api("/api/login", {
        method: "POST",
        body: JSON.stringify(payload)
    });

    state.token = response.token;
    state.user = response.user;
    persistSession();
    renderSession();
    showToast("Login realizado com sucesso.");
    event.currentTarget.reset();
}

async function onRegister(event) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const payload = Object.fromEntries(form.entries());

    const response = await api("/api/register", {
        method: "POST",
        body: JSON.stringify(payload)
    });

    state.token = response.token;
    state.user = response.user;
    persistSession();
    renderSession();
    showToast("Conta criada com sucesso.");
    event.currentTarget.reset();
}

async function onChangePassword(event) {
    event.preventDefault();
    if (!state.token) {
        showToast("Faça login para alterar a senha.");
        return;
    }

    const form = new FormData(event.currentTarget);
    const payload = Object.fromEntries(form.entries());
    await api("/api/account/password", {
        method: "POST",
        body: JSON.stringify(payload)
    });

    showToast("Senha atualizada.");
    event.currentTarget.reset();
}

async function onSaveProduct(event) {
    event.preventDefault();
    if (!state.user?.admin) {
        showToast("Apenas administradores podem salvar produtos.");
        return;
    }

    const form = new FormData(event.currentTarget);
    const payload = Object.fromEntries(form.entries());
    const id = payload.id;
    delete payload.id;

    await api(id ? `/api/products/${id}` : "/api/products", {
        method: id ? "PUT" : "POST",
        body: JSON.stringify(payload)
    });

    showToast(id ? "Produto atualizado." : "Produto criado.");
    event.currentTarget.reset();
    await loadProducts();
}

async function onCheckout() {
    if (!state.token) {
        showToast("Faça login para finalizar o pedido.");
        return;
    }
    if (state.cart.length === 0) {
        showToast("Seu carrinho ainda está vazio.");
        return;
    }

    const response = await api("/api/orders", {
        method: "POST",
        body: JSON.stringify({ productIds: state.cart.join(",") })
    });

    state.cart = [];
    renderCart();
    await loadProducts();
    showToast(`Pedido ${response.id.slice(0, 8)} criado com total de ${formatCurrency(response.total)}.`);
}

function fillAdminForm(product) {
    if (!state.user?.admin) {
        return;
    }
    const form = document.getElementById("productForm");
    form.elements.id.value = product.id;
    form.elements.name.value = product.name;
    form.elements.description.value = product.description;
    form.elements.category.value = product.category;
    form.elements.price.value = product.price;
    form.elements.stock.value = product.stock;
    showToast("Produto carregado no painel para edição.");
}

function logout() {
    state.token = "";
    state.user = null;
    localStorage.removeItem("store_token");
    localStorage.removeItem("store_user");
    renderSession();
}

function persistSession() {
    localStorage.setItem("store_token", state.token);
    localStorage.setItem("store_user", JSON.stringify(state.user));
}

async function api(url, options = {}) {
    const headers = {
        "Content-Type": "application/json",
        ...(options.headers || {})
    };

    if (state.token) {
        headers.Authorization = `Bearer ${state.token}`;
    }

    const response = await fetch(url, { ...options, headers });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
        showToast(data.error || "Não foi possível concluir a ação.");
        throw new Error(data.error || "Request failed");
    }
    return data;
}

function showToast(message) {
    toast.textContent = message;
    toast.classList.remove("hidden");
    clearTimeout(showToast.timer);
    showToast.timer = setTimeout(() => toast.classList.add("hidden"), 2600);
}

function formatCurrency(value) {
    return new Intl.NumberFormat("pt-BR", {
        style: "currency",
        currency: "BRL"
    }).format(value);
}
